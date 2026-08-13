package com.vkpdeveloper.ftw.onboarding

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.backup.BackupController
import com.vkpdeveloper.ftw.backup.BackupRepository
import com.vkpdeveloper.ftw.backup.BackupWorker
import com.vkpdeveloper.ftw.backup.auth.DriveAuthorizer
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.hideStatusBar
import com.vkpdeveloper.ftw.helper.isEinkDisplay
import com.vkpdeveloper.ftw.helper.isTablet
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlinx.coroutines.launch

/**
 * First-launch welcome. One screen, one button, then the launcher.
 *
 * Deliberately asks for nothing. FTW works out of the box: files go to its own
 * storage until the user points it somewhere else, and Android prompts for the
 * home role on its own once they press Home. Everything else (default launcher,
 * sync folder, spend detection, gestures) is offered in context or from
 * Settings → Setup, where it can be read when it's actually wanted.
 *
 * The single exception is a Google Drive restore, which has to run before the
 * user starts writing new data over an older install's.
 */
class OnboardingActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs

    /** Drive restore state, rendered by [OnboardingScreen]. */
    private var restoreState by mutableStateOf(RestoreUiState())

    private val backupRepository by lazy { BackupRepository(applicationContext) }

    /**
     * Google's consent screen comes back as an activity result rather than a
     * browser redirect. A dismissed dialog is RESULT_CANCELED — a normal
     * outcome, so it just returns the screen to its resting state.
     */
    private val consentLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode != android.app.Activity.RESULT_OK) {
            restoreState = restoreState.copy(busy = false, message = "")
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            runCatching { backupRepository.completeSignIn(result.data) }
                .onSuccess { restoreLatest() }
                .onFailure { error ->
                    restoreState = restoreState.copy(
                        busy = false,
                        message = error.message ?: "Google sign-in failed",
                    )
                }
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = Prefs(this)
        if (isEinkDisplay()) prefs.appTheme = AppCompatDelegate.MODE_NIGHT_NO
        AppCompatDelegate.setDefaultNightMode(prefs.appTheme)
        super.onCreate(savedInstanceState)

        // Match MainActivity's orientation policy.
        if (!isTablet(this) && Build.VERSION.SDK_INT != Build.VERSION_CODES.O) {
            try {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } catch (_: IllegalStateException) {
                // Translucent + portrait is rejected on Android O exact; ignore.
            }
        }

        hideStatusBar()

        setContent {
            FtwTheme {
                OnboardingScreen(
                    onStart = ::finishOnboarding,
                    onStartDriveRestore = ::startDriveRestore,
                    restoreState = restoreState,
                    // E-ink panels ghost on animation; use plain content.
                    reduceMotion = isEinkDisplay(),
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Returning from the Google consent screen can re-show the status bar.
        hideStatusBar()
    }

    // ── Drive restore ────────────────────────────────────────────────────────

    /**
     * Either starts a Google sign-in, or — once signed in — lists what's in
     * Drive and restores the newest archive.
     */
    private fun startDriveRestore() {
        if (restoreState.busy) return
        if (!backupRepository.isConfigured) {
            restoreState = restoreState.copy(
                message = "Restoring from Drive needs Google Play services, which this device doesn't have.",
            )
            return
        }

        restoreState = restoreState.copy(busy = true, message = "Asking Google…")
        lifecycleScope.launch {
            runCatching { backupRepository.beginSignIn() }
                .onSuccess { outcome ->
                    when (outcome) {
                        is DriveAuthorizer.Outcome.NeedsConsent -> {
                            // Picks up in the consentLauncher callback.
                            restoreState = restoreState.copy(message = "")
                            runCatching {
                                consentLauncher.launch(
                                    IntentSenderRequest.Builder(outcome.pendingIntent.intentSender).build(),
                                )
                            }.onFailure {
                                restoreState = restoreState.copy(
                                    busy = false,
                                    message = it.message ?: "Could not open the Google consent screen.",
                                )
                            }
                        }
                        // Already granted on this device — no UI at all. Still
                        // has to record the account: driveAccountEmail is what
                        // arms the daily worker, and it is deny-listed from
                        // restores, so nothing else would ever set it.
                        is DriveAuthorizer.Outcome.Authorized -> {
                            runCatching { backupRepository.refreshAccountEmail() }
                                .onFailure { Log.w(TAG, "Could not read Drive account", it) }
                            restoreLatest()
                        }
                    }
                }
                .onFailure { error ->
                    restoreState = restoreState.copy(
                        busy = false,
                        message = error.message ?: "Google sign-in failed",
                    )
                }
        }
    }

    /**
     * Restore the newest archive. Onboarding deliberately doesn't offer a picker
     * — at this point the user wants their phone back, not a filing decision.
     * Older archives are still reachable from Settings → Backup.
     */
    private suspend fun restoreLatest() {
        restoreState = restoreState.copy(busy = true, message = "Looking for backups…")
        runCatching {
            val backups = backupRepository.listBackups()
            val newest = backups.firstOrNull() ?: return@runCatching null
            restoreState = restoreState.copy(busy = true, message = "Restoring…")
            backupRepository.restore(newest)
        }
            .onSuccess { summary ->
                restoreState = if (summary == null) {
                    restoreState.copy(busy = false, message = "No backups found in this Google account.")
                } else {
                    BackupController.sync(prefs)
                    // An account exists now, so arm the daily job.
                    BackupWorker.schedule(applicationContext)
                    restoreState.copy(
                        isDone = true,
                        busy = false,
                        message = if (summary.isPartial) {
                            "${summary.safFilesFailed} file(s) couldn't be written."
                        } else {
                            ""
                        },
                        doneSummary = "Restored: ${summary.manifest.summary()}.",
                    )
                }
            }
            .onFailure { error ->
                restoreState = restoreState.copy(
                    busy = false,
                    message = error.message ?: "Could not restore from Drive.",
                )
            }
    }

    private fun finishOnboarding() {
        prefs.onboardingDone = true
        prefs.onboardingStep = 0
        if (prefs.firstOpenTime == 0L) {
            prefs.firstOpenTime = System.currentTimeMillis()
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    companion object {
        private const val TAG = "FTW-ONBOARD"

        /** Convenience: route the user back into the welcome screen from settings. */
        fun start(context: Context) {
            context.startActivity(
                Intent(context, OnboardingActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

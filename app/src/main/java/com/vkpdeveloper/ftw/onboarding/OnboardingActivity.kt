package com.vkpdeveloper.ftw.onboarding

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.config.BudgetStore
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import com.vkpdeveloper.ftw.helper.hideStatusBar
import com.vkpdeveloper.ftw.helper.isDefaultLauncher
import com.vkpdeveloper.ftw.helper.isEinkDisplay
import com.vkpdeveloper.ftw.helper.isTablet
import com.vkpdeveloper.ftw.helper.openHomeSettings
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlinx.coroutines.launch

/**
 * First-launch welcome flow. Launched by [MainActivity] when
 * [Prefs.onboardingDone] is false. Owns the only two system intents the
 * user is asked to satisfy up front:
 *  - ROLE_HOME / home settings
 *  - SAF tree picker for the root folder (config + finance data)
 *
 * Every other permission (SMS, overlay, notification listener, battery
 * exemption, contacts, call, accessibility, usage stats) is now asked
 * just-in-time when the relevant feature is invoked, or from the
 * Settings → System → Setup hub.
 *
 * Activity is registered with launchMode=standard so SAF results land
 * normally (MIUI/HyperOS drops sub-activity results when launchMode is
 * singleTask, which is why MainActivity uses the picker proxy).
 */
class OnboardingActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs

    /** Compose-side hook that re-reads PermissionStatus after a system grant. */
    private var refreshTick by mutableIntStateOf(0)

    private val homeRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // No matter the result code, refresh — isDefaultLauncher() reads current state.
        refreshTick++
    }

    private val folderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri == null) {
            showToast("Folder selection canceled")
            return@registerForActivityResult
        }
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            Log.e(TAG, "takePersistableUriPermission failed", e)
            showToast("Permission denied for that folder")
            return@registerForActivityResult
        }
        MoneyLogRepository(this).ensureFinanceDirectory(uri)
            .onSuccess {
                prefs.moneyLogDirectoryUri = uri.toString()
                showToast("Folder set")
                lifecycleScope.launch {
                    val ctx = applicationContext
                    if (AppConfigStore.configFileExists(ctx)) {
                        AppConfigStore.refresh(ctx)
                    } else {
                        AppConfigStore.ensureExists(ctx)
                    }
                    val pulled = BudgetStore.refresh(ctx)
                    if (!pulled) BudgetStore.ensureExists(ctx)
                }
                refreshTick++
            }
            .onFailure {
                Log.e(TAG, "ensureFinanceDirectory failed", it)
                prefs.moneyLogDirectoryUri = ""
                showToast(it.message ?: "Could not create finance folder")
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

        // Stepper sits at the very top; keep the status bar out of the way
        // for the whole flow.
        hideStatusBar()

        setContent {
            FtwTheme {
                // refreshTick is read so recomposition picks up post-grant state.
                @Suppress("UNUSED_VARIABLE")
                val tick = refreshTick
                OnboardingScreen(
                    initialStep = prefs.onboardingStep,
                    onStepChanged = { prefs.onboardingStep = it },
                    onPickHomeRole = ::launchHomeRolePicker,
                    isDefaultLauncher = { isDefaultLauncher() },
                    onPickFolder = { runCatching { folderLauncher.launch(null) } },
                    isFolderSet = { prefs.moneyLogDirectoryUri.isNotBlank() },
                    onFinish = ::finishOnboarding,
                    // E-ink panels ghost on looping animation; render demos
                    // as static frames and swap pages with plain fades.
                    reduceMotion = isEinkDisplay(),
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Returning from role/SAF/system pages can re-show the status bar.
        hideStatusBar()
        // User may return after granting via system Settings; force recompose.
        refreshTick++
    }

    private fun launchHomeRolePicker() {
        val intent = PermissionStatus.homeRoleIntent(this)
        if (intent != null) {
            try {
                homeRoleLauncher.launch(intent)
                return
            } catch (e: Exception) {
                Log.e(TAG, "home role intent failed", e)
            }
        }
        // Pre-Q or role manager unavailable: open home settings and trust user.
        openHomeSettings()
    }

    private fun finishOnboarding(wantsSpendSetup: Boolean) {
        prefs.onboardingDone = true
        prefs.onboardingStep = 0
        if (prefs.firstOpenTime == 0L) {
            prefs.firstOpenTime = System.currentTimeMillis()
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(MainActivity.EXTRA_OPEN_SPEND_SETUP, wantsSpendSetup)
        )
        finish()
    }

    companion object {
        private const val TAG = "FTW-ONBOARD"

        /** Convenience: route the user back into onboarding from settings. */
        fun start(context: Context) {
            context.startActivity(
                Intent(context, OnboardingActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

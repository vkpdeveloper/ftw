package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.backup.BackupController
import com.vkpdeveloper.ftw.backup.BackupRepository
import com.vkpdeveloper.ftw.backup.BackupWorker
import com.vkpdeveloper.ftw.backup.DriveBackupAvailability
import com.vkpdeveloper.ftw.backup.auth.DriveAuthorizer
import com.vkpdeveloper.ftw.backup.drive.DriveException
import com.vkpdeveloper.ftw.backup.drive.DriveFile
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings → Backup. Connect a Google account, back up on demand, restore an
 * earlier archive, and turn the daily job on or off.
 *
 * Backups live in Drive's hidden `appDataFolder`, so there is nothing for the
 * user to browse — this screen is the only view of them.
 */
@Composable
fun BackupScreen(prefs: Prefs, onRestoreFinished: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = remember { BackupRepository(context) }

    var busy by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var backups by remember { mutableStateOf<List<DriveFile>?>(null) }
    var pendingRestore by remember { mutableStateOf<DriveFile?>(null) }
    var statusLine by remember { mutableStateOf("") }

    // Backups run in a worker, so watch its state rather than a local flag —
    // this stays right if the user leaves the screen mid-upload and comes back.
    // remember: getWorkInfosForUniqueWorkLiveData builds a fresh LiveData (and a
    // fresh Room query) on every call, so an unremembered one would churn an
    // observer on every recomposition.
    val workManager = remember(context) { WorkManager.getInstance(context) }
    val manualWork by remember(workManager) {
        workManager.getWorkInfosForUniqueWorkLiveData(Constants.BACKUP_ONESHOT_NAME)
    }.observeAsNullableState()
    // Watch every chain, not just the manual one: the nightly and catch-up runs
    // upload the same archive, and offering "Back up now" or a restore while one
    // is in flight would have two workers reading and writing the same tree.
    val scheduledWork by remember(workManager) {
        workManager.getWorkInfosForUniqueWorkLiveData(Constants.BACKUP_WORKER_NAME)
    }.observeAsNullableState()
    val catchUpWork by remember(workManager) {
        workManager.getWorkInfosForUniqueWorkLiveData(Constants.BACKUP_CATCHUP_NAME)
    }.observeAsNullableState()

    val isBackingUp = listOf(manualWork, scheduledWork, catchUpWork)
        .any { infos -> infos?.any { it.state == WorkInfo.State.RUNNING } == true }

    // Refresh the stats — and any error the worker recorded — once a run ends.
    LaunchedEffect(isBackingUp) {
        if (!isBackingUp) {
            BackupController.sync(prefs)
            statusLine = BackupController.lastError
        }
    }

    // Google's consent screen is a PendingIntent from Play Services, so its
    // result arrives here rather than through a browser redirect. A dismissed
    // dialog comes back RESULT_CANCELED, which is a normal outcome and not
    // worth an error.
    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            statusLine = ""
            busy = false
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            runCatching { repository.completeSignIn(result.data) }
                .onSuccess { email ->
                    BackupController.sync(prefs)
                    // An account exists now, so arm the daily job.
                    BackupWorker.schedule(context)
                    statusLine = ""
                    context.showToast("Connected to $email")
                }
                .onFailure { statusLine = errorText(it) }
            busy = false
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        BackupController.sync(prefs)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp),
    ) {
        HiddenSubScreenTitleSpace("Backup")

        if (!DriveBackupAvailability.isAvailable(context)) {
            AccordionSection(title = "Backup", expanded = true, onToggle = {}) {
                Explainer(
                    "Drive backup needs Google Play services, which this device doesn't have. " +
                        "Everything else in FTW works as usual — your data is already plain " +
                        "JSON in your FTW folder, so you can back that folder up however you like.",
                )
            }
            Spacer(Modifier.height(64.dp))
            return
        }

        AccordionSection(title = "Google Drive", expanded = true, onToggle = {}) {
            if (!BackupController.isSignedIn) {
                Explainer(
                    "Your habits, tasks, finance files and settings go into a hidden folder " +
                        "in your Google Drive — nothing else can see it, and it won't clutter " +
                        "your files.",
                )
                Spacer(Modifier.height(4.dp))
                Explainer("Backups aren't encrypted with a password, so anyone with your Google account can read them.")
                Spacer(Modifier.height(12.dp))
                Cta(
                    label = if (busy) "CONNECTING…" else "CONNECT GOOGLE DRIVE",
                    enabled = !busy,
                    onClick = {
                        busy = true
                        statusLine = "Asking Google…"
                        scope.launch {
                            runCatching { repository.beginSignIn() }
                                .onSuccess { outcome ->
                                    when (outcome) {
                                        is DriveAuthorizer.Outcome.NeedsConsent -> {
                                            statusLine = ""
                                            // busy stays true until the launcher
                                            // returns — unless launch() itself
                                            // fails, which would otherwise leave
                                            // every CTA disabled for good.
                                            runCatching {
                                                consentLauncher.launch(
                                                    IntentSenderRequest.Builder(
                                                        outcome.pendingIntent.intentSender,
                                                    ).build(),
                                                )
                                            }.onFailure {
                                                statusLine = errorText(it)
                                                busy = false
                                            }
                                        }
                                        // Already granted — Play Services handed
                                        // a token back with no UI at all.
                                        is DriveAuthorizer.Outcome.Authorized -> {
                                            runCatching { repository.refreshAccountEmail() }
                                                .onSuccess { email ->
                                                    BackupController.sync(prefs)
                                                    BackupWorker.schedule(context)
                                                    statusLine = ""
                                                    context.showToast("Connected to $email")
                                                }
                                                .onFailure { statusLine = errorText(it) }
                                            busy = false
                                        }
                                    }
                                }
                                .onFailure {
                                    statusLine = errorText(it)
                                    busy = false
                                }
                        }
                    },
                )
            } else {
                SettingsRow(label = "Account", value = BackupController.accountEmail)
                SettingsRow(
                    label = "Last backup",
                    value = BackupController.relativeTime(BackupController.lastBackupAt),
                )
                if (BackupController.lastBackupAt > 0L) {
                    SettingsRow(
                        label = "Size",
                        value = BackupController.formatSize(BackupController.lastSizeBytes),
                    )
                }
                SettingsRow(
                    label = "Daily backup",
                    value = if (BackupController.dailyEnabled) "On" else "Off",
                    onClick = {
                        BackupController.setDailyEnabled(prefs, !BackupController.dailyEnabled)
                        // schedule() enqueues or cancels to match the new state.
                        BackupWorker.schedule(context)
                    },
                )

                SectionDivider()

                Cta(
                    label = if (isBackingUp) "BACKING UP…" else "BACK UP NOW",
                    enabled = !busy && !isBackingUp,
                    onClick = {
                        // Handed to the worker rather than run in this scope:
                        // rememberCoroutineScope dies when the user navigates
                        // away, which would kill an upload mid-flight. The
                        // worker also carries the progress notification.
                        BackupWorker.runNow(context)
                        statusLine = ""
                        // "Started" would be a lie if one is already queued —
                        // ExistingWorkPolicy.KEEP drops the duplicate.
                        context.showToast("Backing up in the background")
                        BackupController.sync(prefs)
                    },
                )

                Spacer(Modifier.height(4.dp))

                Cta(
                    label = "RESTORE FROM BACKUP",
                    // Not while a backup runs: restore rewrites the same Prefs
                    // and root files the archiver is reading, which would upload
                    // a half-old, half-restored archive and cache its hash.
                    enabled = !busy && !isBackingUp,
                    onClick = {
                        // Restore writes finance/config/log files into the FTW
                        // Root, and a persisted SAF grant does not survive a
                        // reinstall — so there has to be a live one first.
                        if (prefs.moneyLogDirectoryUri.isBlank()) {
                            statusLine = "Pick your FTW folder in Settings → System first."
                            return@Cta
                        }
                        busy = true
                        statusLine = "Looking for backups…"
                        scope.launch {
                            runCatching { repository.listBackups() }
                                .onSuccess {
                                    backups = it
                                    statusLine = if (it.isEmpty()) "No backups in Drive yet." else ""
                                }
                                .onFailure { statusLine = errorText(it) }
                            busy = false
                        }
                    },
                )

                Spacer(Modifier.height(4.dp))

                // "Disconnect", not "Sign out": this stops FTW backing up and
                // forgets the account locally, but deliberately leaves the
                // Google-account grant alone. Claiming to sign the user out of
                // Google would be a lie — reconnecting takes one tap.
                Cta(
                    label = if (confirmSignOut) "TAP AGAIN TO DISCONNECT" else "DISCONNECT",
                    enabled = !busy,
                    onClick = {
                        if (!confirmSignOut) {
                            confirmSignOut = true
                            return@Cta
                        }
                        confirmSignOut = false
                        scope.launch {
                            repository.signOut()
                            BackupController.sync(prefs)

                            // Cancels the daily job — no account, nothing to do.
                            BackupWorker.schedule(context)
                            backups = null
                            statusLine = ""
                            context.showToast("Disconnected. Backups in Drive were kept.")
                        }
                    },
                )
            }

            if (statusLine.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                FtwText(
                    text = statusLine,
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans80,
                )
            }
        }

        backups?.takeIf { it.isNotEmpty() }?.let { available ->
            Spacer(Modifier.height(12.dp))
            AccordionSection(title = "Restore", expanded = true, onToggle = {}) {
                Explainer(
                    "Restoring replaces this device's habits, tasks, finance files and " +
                        "settings, then restarts FTW. It can't be undone.",
                )
                Spacer(Modifier.height(8.dp))
                available.forEach { file ->
                    val selected = pendingRestore?.id == file.id
                    SettingsRow(
                        label = formatTimestamp(file.createdTimeMs),
                        value = when {
                            busy && selected -> "Restoring…"
                            selected -> "Tap to confirm"
                            else -> BackupController.formatSize(file.sizeBytes)
                        },
                        onClick = {
                            if (busy) return@SettingsRow
                            if (!selected) {
                                pendingRestore = file
                                return@SettingsRow
                            }
                            busy = true
                            statusLine = "Restoring…"
                            scope.launch {
                                runCatching { repository.restore(file) }
                                    .onSuccess { summary ->
                                        statusLine = ""
                                        context.showToast(
                                            if (summary.isPartial) {
                                                "Restored, but ${summary.safFilesFailed} file(s) " +
                                                    "couldn't be written. Restarting."
                                            } else {
                                                "Restored ${summary.manifest.summary()}. Restarting."
                                            },
                                        )
                                        // MainActivity seeds the font, ink,
                                        // currency and alias controllers from
                                        // Prefs in onCreate, and bakes text
                                        // scale into the Configuration in
                                        // attachBaseContext. Recreating re-runs
                                        // both; a recomposition alone would show
                                        // the old theme over restored data.
                                        onRestoreFinished()
                                    }
                                    .onFailure { statusLine = errorText(it) }
                                BackupController.sync(prefs)
                                pendingRestore = null
                                busy = false
                            }
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(64.dp))
    }
}

/**
 * Text CTA. FTW has no filled buttons — every action in the app is a tappable
 * label, so a disabled one dims rather than greying a button chrome.
 */
@Composable
private fun Cta(label: String, enabled: Boolean, onClick: () -> Unit) {
    FtwText(
        text = label,
        style = FtwTheme.typography.textSmallBold,
        alpha = if (enabled) 1f else 0.4f,
        modifier = Modifier
            .then(if (enabled) Modifier.clickable { onClick() } else Modifier)
            .padding(vertical = 10.dp, horizontal = 8.dp),
    )
}

/**
 * Observe a LiveData without pulling in compose-runtime-livedata. Same shape as
 * the helper HomeScreen already uses, which is private to that file.
 */
@Composable
private fun <T> LiveData<T>.observeAsNullableState(): State<T?> {
    val state = remember { mutableStateOf(this.value) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(this, owner) {
        val observer = Observer<T> { value -> state.value = value }
        observe(owner, observer)
        onDispose { removeObserver(observer) }
    }
    return state
}

@Composable
private fun Explainer(text: String) {
    FtwText(
        text = text,
        style = FtwTheme.typography.textSmall,
        color = FtwTheme.colors.primaryTrans50,
        modifier = Modifier.padding(horizontal = 8.dp),
    )
}

private fun errorText(error: Throwable): String = when (error) {
    is DriveException -> error.userMessage()
    else -> error.message ?: "Something went wrong."
}

private fun formatTimestamp(millis: Long): String =
    if (millis <= 0L) {
        "Unknown date"
    } else {
        SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(millis))
    }

package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.backup.BackupRepository
import com.vkpdeveloper.ftw.backup.BackupWorker
import com.vkpdeveloper.ftw.backup.DriveBackupAvailability
import com.vkpdeveloper.ftw.backup.auth.DriveAuthorizer
import com.vkpdeveloper.ftw.backup.drive.DriveException
import com.vkpdeveloper.ftw.backup.drive.DriveFile
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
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
fun BackupPage(
    prefs: Prefs,
    applyLoadedLock: (loaded: AppConfig?, then: () -> Unit) -> Unit,
    onBack: () -> Unit,
    onRestoreFinished: () -> Unit,
) {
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

    val available = DriveBackupAvailability.isAvailable(context)
    SettingsPage(title = "Backup", onBack = onBack) {
        if (!available) {
            SettingsNote(
                "Drive backup needs Google Play services, which this device doesn't have. " +
                    "Your data is plain JSON in your storage folder (Settings > Advanced > Storage folder), so you can back that folder up however you like.",
            )
            return@SettingsPage
        }

        if (!BackupController.isSignedIn) {
            SettingsNote(
                "Habits, tasks, money files and settings go into a hidden Drive folder only CalmOS can see. " +
                    "Backups aren't password protected, so anyone with your Google account can read them.",
            )
            SolidButton(if (busy) "Connecting" else "Connect Google Drive") {
                if (busy) return@SolidButton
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
            }
        } else {
            SettingsCard {
                ValueRow("Account", BackupController.accountEmail)
                ValueRow("Last backup", BackupController.relativeTime(BackupController.lastBackupAt))
                if (BackupController.lastBackupAt > 0L) {
                    ValueRow("Size", BackupController.formatSize(BackupController.lastSizeBytes))
                }
                SwitchRow("Daily backup", BackupController.dailyEnabled) {
                    BackupController.setDailyEnabled(prefs, it)
                    // schedule() enqueues or cancels to match the new state.
                    BackupWorker.schedule(context)
                }
            }
            SettingsCard {
                ActionRow("Back up now", if (isBackingUp) "Backing up" else "Back up") {
                    if (busy || isBackingUp) return@ActionRow
                    // Handed to the worker: this scope dies when the user
                    // leaves, which would kill an upload mid-flight.
                    BackupWorker.runNow(context)
                    statusLine = ""
                    context.showToast("Backing up in the background")
                    BackupController.sync(prefs)
                }
                // Not while a backup runs: restore rewrites the files the
                // archiver is reading.
                ActionRow("Restore", "Find backups") {
                    if (busy || isBackingUp) return@ActionRow
                    busy = true
                    statusLine = "Looking for backups"
                    scope.launch {
                        runCatching { repository.listBackups() }
                            .onSuccess {
                                backups = it
                                statusLine = if (it.isEmpty()) "No backups in Drive yet." else ""
                            }
                            .onFailure { statusLine = errorText(it) }
                        busy = false
                    }
                }
                // "Disconnect", not "Sign out": the Google grant stays, ftw
                // only forgets the account.
                SettingsItem("Disconnect", titleColor = DangerColor, onClick = { if (!busy) confirmSignOut = true })
            }
        }

        if (statusLine.isNotBlank()) SettingsNote(statusLine)

        backups?.takeIf { it.isNotEmpty() }?.let { list ->
            SettingsCard(label = "Backups") {
                list.forEach { file ->
                    ValueRow(formatTimestamp(file.createdTimeMs), BackupController.formatSize(file.sizeBytes)) {
                        if (!busy) pendingRestore = file
                    }
                }
            }
        }
    }

    pendingRestore?.let { file ->
        FtwSheet(onDismiss = { if (!busy) pendingRestore = null }, title = "Restore ${formatTimestamp(file.createdTimeMs)}?") {
            SheetText("This replaces habits, tasks, money files and settings on this phone, then restarts CalmOS. It can't be undone.")
            PopupButtons(
                ghost = "Cancel",
                solid = if (busy) "Restoring" else "Restore",
                onGhost = { if (!busy) pendingRestore = null },
            ) {
                if (busy) return@PopupButtons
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
                            // The backup's App lock settings are the one part
                            // a restore doesn't apply on its own: they wait for
                            // a successful prompt. Then restart either way.
                            //
                            // MainActivity seeds the font, ink, currency and
                            // alias controllers from Prefs in onCreate, and
                            // bakes text scale into the Configuration in
                            // attachBaseContext. Recreating re-runs both; a
                            // recomposition alone would show the old theme
                            // over restored data.
                            applyLoadedLock(summary.config, onRestoreFinished)
                        }
                        .onFailure { statusLine = errorText(it) }
                    BackupController.sync(prefs)
                    pendingRestore = null
                    busy = false
                }
            }
        }
    }

    if (confirmSignOut) {
        FtwSheet(onDismiss = { confirmSignOut = false }, title = "Disconnect Drive?") {
            SheetText("Backups already in Drive are kept. Reconnecting takes one tap.")
            PopupButtons(ghost = "Cancel", solid = "Disconnect", danger = true, onGhost = { confirmSignOut = false }) {
                confirmSignOut = false
                scope.launch {
                    repository.signOut()
                    BackupController.sync(prefs)
                    // Cancels the daily job: no account, nothing to do.
                    BackupWorker.schedule(context)
                    backups = null
                    statusLine = ""
                    context.showToast("Disconnected. Backups in Drive were kept.")
                }
            }
        }
    }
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

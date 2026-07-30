package com.vkpdeveloper.ftw.backup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vkpdeveloper.ftw.data.Prefs

/**
 * Compose-observable mirror of the backup state held in [Prefs].
 *
 * Same idiom as [com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController]:
 * SharedPreferences reads don't recompose, so a screen that read `prefs` directly
 * would show a stale "last backup" the moment a worker finished. Everything that
 * mutates backup state calls [sync] afterwards.
 */
object BackupController {

    var accountEmail by mutableStateOf("")
        private set

    var lastBackupAt by mutableLongStateOf(0L)
        private set

    var lastSizeBytes by mutableLongStateOf(0L)
        private set

    var status by mutableStateOf(Prefs.BACKUP_STATUS_IDLE)
        private set

    var progressPercent by mutableIntStateOf(0)
        private set

    var lastError by mutableStateOf("")
        private set

    var dailyEnabled by mutableStateOf(true)
        private set

    val isSignedIn: Boolean get() = accountEmail.isNotBlank()

    /** Seed from Prefs. Called in `MainActivity.onCreate` with the other controllers. */
    fun init(prefs: Prefs) = sync(prefs)

    /** Re-read Prefs. Call on resume and after any backup/restore operation. */
    fun sync(prefs: Prefs) {
        accountEmail = prefs.driveAccountEmail
        lastBackupAt = prefs.backupLastAt
        lastSizeBytes = prefs.backupLastSizeBytes
        progressPercent = prefs.backupProgressPercent
        lastError = prefs.backupLastError
        dailyEnabled = prefs.backupDailyEnabled

        // A process killed mid-upload leaves "running" behind — no finally can
        // fix that, so it's caught here on the next read rather than pinning the
        // UI on "Backing up…" forever. Only ever reclaimed when nothing in this
        // process is actually running, so a live backup is never disowned.
        val stored = prefs.backupStatus
        status = if (stored == Prefs.BACKUP_STATUS_RUNNING && !runInProgress) {
            prefs.backupStatus = Prefs.BACKUP_STATUS_IDLE
            prefs.backupProgressPercent = 0
            progressPercent = 0
            Prefs.BACKUP_STATUS_IDLE
        } else {
            stored
        }
    }

    /**
     * Backups running in this process. A run started by a *previous* process
     * cannot increment it, which is exactly what distinguishes a live upload
     * from one abandoned by a process kill.
     *
     * A counter, not a flag: a manual "Back up now" can overlap the daily
     * worker (same process), and a flag would let whichever finished first
     * declare the other dead.
     */
    private val runsInProgress = java.util.concurrent.atomic.AtomicInteger(0)

    private val runInProgress: Boolean get() = runsInProgress.get() > 0

    fun markRunStarted() {
        runsInProgress.incrementAndGet()
    }

    fun markRunFinished() {
        runsInProgress.updateAndGet { current -> if (current > 0) current - 1 else 0 }
    }

    fun setDailyEnabled(prefs: Prefs, enabled: Boolean) {
        prefs.backupDailyEnabled = enabled
        dailyEnabled = enabled
    }

    /**
     * Optimistic local update while a backup runs. The worker writes progress
     * into Prefs, but an in-process backup should repaint without waiting for the
     * next [sync].
     */
    fun setProgress(percent: Int) {
        status = Prefs.BACKUP_STATUS_RUNNING
        progressPercent = percent
    }

    /** Subtitle for the Settings menu row. */
    fun menuSubtitle(context: android.content.Context): String = when {
        !DriveBackupAvailability.isAvailable(context) -> "Needs Google Play services"
        accountEmail.isBlank() -> "Not connected"
        status == Prefs.BACKUP_STATUS_RUNNING -> "Backing up… $progressPercent%"
        status == Prefs.BACKUP_STATUS_ERROR -> "Last backup failed"
        lastBackupAt == 0L -> "Connected · never backed up"
        else -> "Last backup ${relativeTime(lastBackupAt)}"
    }

    fun relativeTime(timestamp: Long, now: Long = System.currentTimeMillis()): String {
        if (timestamp <= 0L) return "never"
        val minutes = (now - timestamp) / 60_000L
        return when {
            minutes < 1L -> "just now"
            minutes < 60L -> "${minutes}m ago"
            minutes < 24 * 60L -> "${minutes / 60L}h ago"
            minutes < 48 * 60L -> "yesterday"
            else -> "${minutes / (24 * 60L)}d ago"
        }
    }

    fun formatSize(bytes: Long): String = when {
        bytes <= 0L -> "—"
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
        else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

/**
 * Whether Drive backup can work on this device at all. Split out so
 * [BackupController] — which the UI touches on every recomposition — doesn't
 * have to construct a [BackupRepository] to answer.
 *
 * Authorization runs through Google Identity Services, so the feature is
 * genuinely unavailable without Play Services (de-Googled ROMs, some Huawei
 * devices). Everything else in FTW keeps working there; only backup goes dark.
 */
object DriveBackupAvailability {

    /**
     * Only a positive result is cached. `isGooglePlayServicesAvailable` also
     * reports transient states — SERVICE_UPDATING while Play Services updates
     * itself in the background — and caching one of those would lock the user
     * out of backup until they killed the app.
     */
    @Volatile
    private var known = false

    fun isAvailable(context: android.content.Context): Boolean {
        if (known) return true
        val available = com.google.android.gms.common.GoogleApiAvailability.getInstance()
            .isGooglePlayServicesAvailable(context.applicationContext) ==
            com.google.android.gms.common.ConnectionResult.SUCCESS
        if (available) known = true
        return available
    }
}

package com.vkpdeveloper.ftw.backup

import android.content.Context
import android.content.Intent
import android.util.Log
import com.vkpdeveloper.ftw.backup.archive.BackupArchiver
import com.vkpdeveloper.ftw.backup.archive.BackupManifest
import com.vkpdeveloper.ftw.backup.archive.BackupRestorer
import com.vkpdeveloper.ftw.backup.auth.DriveAuthException
import com.vkpdeveloper.ftw.backup.auth.DriveAuthorizer
import com.vkpdeveloper.ftw.backup.drive.DriveApi
import com.vkpdeveloper.ftw.backup.drive.DriveFile
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.spents.SpentsSyncWorker
import com.vkpdeveloper.ftw.update.Updates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The backup feature's seam: owns the OkHttp client, the auth repository and the
 * Drive API, and exposes the handful of operations the UI and the worker need.
 *
 * Deliberately cheap to construct so callers (a Composable, a Worker) can just
 * make one.
 */
class BackupRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = Prefs(appContext)

    private val client = OkHttpClient.Builder()
        // Generous write timeout: a 4 MiB chunk on a weak uplink is slow but not
        // stuck, and killing it would restart work the resumable upload could
        // otherwise continue.
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    private val authorizer = DriveAuthorizer(appContext)
    private val drive = DriveApi(client, authorizer)

    /**
     * Whether Play Services is present and usable. The whole feature depends on
     * it, and it is genuinely absent on de-Googled ROMs — so this is a real
     * state to show, not a formality.
     */
    val isConfigured: Boolean get() = DriveBackupAvailability.isAvailable(appContext)

    // ── sign-in ──────────────────────────────────────────────────────────────

    /**
     * Ask for Drive access. Returns [DriveAuthorizer.Outcome.NeedsConsent] the
     * first time, carrying an intent the caller must launch from an Activity;
     * afterwards it authorizes silently.
     */
    suspend fun beginSignIn(): DriveAuthorizer.Outcome = authorizer.authorize()

    /** Finish a consent screen the caller launched, and cache the account email. */
    suspend fun completeSignIn(data: Intent?): String {
        authorizer.resultFromIntent(data)
        return refreshAccountEmail()
    }

    /**
     * Read the signed-in address from `/about` and cache it for the UI.
     *
     * A blank address is treated as a failure rather than persisted: the whole
     * app reads a blank `driveAccountEmail` as "not connected", so storing one
     * would leave a genuinely-authorized device showing "Not connected" with
     * the daily worker cancelled, and nothing would have thrown.
     */
    suspend fun refreshAccountEmail(): String {
        val account = drive.account()
        val email = account.emailAddress.takeIf { it.isNotBlank() }
            ?: account.displayName?.takeIf { it.isNotBlank() }
            ?: throw DriveAuthException("Google didn't say which account this is. Try connecting again.")
        prefs.driveAccountEmail = email
        return email
    }

    /**
     * Forget the account locally.
     *
     * Deliberately not `revokeAccess`: the user asked FTW to stop backing up,
     * not to tear down a Google-account grant that reconnecting would then have
     * to rebuild from scratch.
     */
    fun signOut() {
        prefs.driveAccountEmail = ""
        prefs.backupStatus = Prefs.BACKUP_STATUS_IDLE
        prefs.backupLastError = ""
        prefs.backupLastContentHash = ""
        prefs.backupLastDriveFileId = ""
        // Clear the stats too: leaving them would show the previous account's
        // "last backup" time after reconnecting to a different one.
        prefs.backupLastAt = 0L
        prefs.backupLastSizeBytes = 0L
        prefs.backupProgressPercent = 0
    }

    // ── backup ───────────────────────────────────────────────────────────────

    /**
     * Build and upload an archive.
     *
     * @param force upload even when nothing changed since the last run. The
     *   manual "Back up now" button sets this; the daily worker doesn't, so an
     *   idle device costs no network at all.
     * @return the uploaded file, or null when the content-hash short-circuit
     *   skipped the upload.
     */
    suspend fun backupNow(
        force: Boolean = false,
        onProgress: (percent: Int) -> Unit = {},
    ): DriveFile? = withContext(Dispatchers.IO) {
        prefs.backupStatus = Prefs.BACKUP_STATUS_RUNNING
        prefs.backupProgressPercent = 0
        prefs.backupLastError = ""
        BackupController.markRunStarted()

        var staged: File? = null
        try {
            val built = BackupArchiver.build(appContext)
            staged = built.file

            if (!force && built.contentHash == prefs.backupLastContentHash) {
                Log.i(TAG, "Backup skipped: nothing changed since the last upload")
                prefs.backupStatus = Prefs.BACKUP_STATUS_OK
                prefs.backupProgressPercent = 100
                return@withContext null
            }

            val uploaded = drive.upload(
                archive = built.file,
                name = BackupArchiver.fileNameFor(built.manifest.createdAt),
                onProgress = { percent ->
                    prefs.backupProgressPercent = percent
                    onProgress(percent)
                },
            )

            prefs.backupLastAt = built.manifest.createdAt
            prefs.backupLastSizeBytes = built.file.length()
            prefs.backupLastContentHash = built.contentHash
            prefs.backupLastDriveFileId = uploaded.id
            prefs.backupStatus = Prefs.BACKUP_STATUS_OK
            prefs.backupProgressPercent = 100

            // Cleanup must never fail an otherwise-good backup.
            runCatching { drive.prune() }.onFailure { Log.w(TAG, "Prune failed", it) }

            uploaded
        } catch (cancellation: CancellationException) {
            // WorkManager stopping the job is routine — a lost network
            // constraint, not a failure the user should see reported as one.
            prefs.backupStatus = Prefs.BACKUP_STATUS_IDLE
            throw cancellation
        } catch (error: Throwable) {
            prefs.backupStatus = Prefs.BACKUP_STATUS_ERROR
            prefs.backupLastError = error.message.orEmpty()
            throw error
        } finally {
            BackupController.markRunFinished()
            staged?.delete()
        }
    }

    // ── restore ──────────────────────────────────────────────────────────────

    suspend fun listBackups(): List<DriveFile> = drive.listBackups()

    /**
     * Download an archive and read its manifest, without applying anything. The
     * caller owns the returned file and must delete it.
     */
    suspend fun peek(file: DriveFile): Pair<File, BackupManifest> = withContext(Dispatchers.IO) {
        // The temp file exists from stagingFile() onward, so the download has to
        // be inside the try or a mid-transfer failure leaks it.
        val local = stagingFile()
        try {
            drive.download(file.id, local)
            local to BackupRestorer.inspect(local)
        } catch (error: Throwable) {
            local.delete()
            throw error
        }
    }

    suspend fun restore(
        file: DriveFile,
        requireRoot: Boolean = true,
    ): BackupRestorer.Summary = withContext(Dispatchers.IO) {
        val local = stagingFile()
        try {
            drive.download(file.id, local)
            BackupRestorer.restore(appContext, local, requireRoot)
        } finally {
            local.delete()
            // A restore cancels the money sync and can change the update switch. Set up again here,
            // so that also happens when it fails or its screen is closed.
            SpentsSyncWorker.schedule(appContext)
            Updates.onAppStart(appContext)
        }
    }

    // Unique per call: a download must never truncate a file another coroutine
    // is still reading.
    private fun stagingFile() = File.createTempFile("ftw-restore-", ".zip", appContext.cacheDir)

    private companion object {
        const val TAG = "BackupRepository"
    }
}

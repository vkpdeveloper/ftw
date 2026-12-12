package com.vkpdeveloper.ftw.backup.archive

import android.content.Context
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.config.BudgetStore
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.spents.SpentsSyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

/**
 * Applies a downloaded archive to this device.
 *
 * The whole archive is validated — format version, encryption scheme, and every
 * entry's SHA-256 — *before* the first byte is written anywhere, so a damaged
 * or incompatible backup is rejected without touching the device.
 *
 * Settings and habits then apply atomically (one `commit()`, one Room
 * transaction). The SAF tree cannot: it is a sequence of independent document
 * provider writes, any of which can fail on their own. Those failures are
 * counted into [Summary.safFilesFailed] and surfaced rather than swallowed.
 */
object BackupRestorer {

    data class Summary(
        val manifest: BackupManifest,
        val safFilesWritten: Int,
        /**
         * Files in the archive that could not be written to the FTW Root —
         * a revoked grant, a full disk, a provider hiccup. Settings and habits
         * apply atomically; the SAF tree does not, so this is reported rather
         * than hidden behind a "Restored" toast.
         */
        val safFilesFailed: Int = 0,
        /**
         * The restored config.json. Its App lock part isn't applied: the
         * caller asks for the fingerprint first (AppConfigStore.heldBackLock).
         */
        val config: AppConfig? = null,
    ) {
        val isPartial: Boolean get() = safFilesFailed > 0
    }

    /** Read and validate the manifest without applying anything. */
    suspend fun inspect(archive: File): BackupManifest = withContext(Dispatchers.IO) {
        ZipFile(archive).use { zip -> validate(zip) }
    }

    /**
     * Full restore. Ordering matters throughout — see the inline notes.
     *
     * @param requireRoot when true, abort if no writable FTW Root is set. The
     *   Settings entry point sets this; onboarding only reaches the restore page
     *   after the folder step, so the root is already in place.
     */
    suspend fun restore(
        context: Context,
        archive: File,
        requireRoot: Boolean = true,
    ): Summary = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)

        ZipFile(archive).use { zip ->
            val manifest = validate(zip)

            val safEntries = zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.startsWith(SafTreeCodec.PREFIX) }
                .map { entry ->
                    SafTreeCodec.Entry(
                        relativePath = entry.name.removePrefix(SafTreeCodec.PREFIX),
                        bytes = zip.getInputStream(entry).use { it.readBytes() },
                    )
                }
                .toList()

            if (requireRoot && safEntries.isNotEmpty() && SafTreeCodec.rootDirectory(context) == null) {
                throw IncompatibleBackupException(
                    "Pick your storage folder first. This backup contains finance and log files " +
                        "that need somewhere to live.",
                )
            }

            // Flush anything the debounce still owes to disk, *then* mute the
            // mirrors. Muting first would drop a pending write; not muting at
            // all would let a queued snapshot overwrite the config.json we are
            // about to restore.
            runCatching { AppConfigStore.snapshotNow(context) }
            runCatching { BudgetStore.snapshotNow(context) }

            // A sync worker started before the restore holds pre-restore finance
            // state and would write it back over the restored files.
            runCatching { WorkManager.getInstance(context).cancelUniqueWork(Constants.SPENTS_SYNC_WORKER_NAME) }

            val safWritten = try {
                // Inside the try: if the second pause throws, the finally still
                // un-pauses the first. Leaving a store paused would silently
                // disable config.json mirroring for the rest of the process.
                AppConfigStore.pauseMirroring()
                BudgetStore.pauseMirroring()

                val written = SafTreeCodec.import(context, safEntries)

                readText(zip, PrefsCodec.FILE_NAME)?.let { PrefsCodec.import(context, it) }

                // Zero the change-detection markers so the stores treat the
                // restored files as new and re-read them, instead of concluding
                // nothing changed and mirroring stale Prefs back over them.
                prefs.configFileLastModified = 0L
                prefs.configFileRootUri = ""
                prefs.budgetFileLastModified = 0L
                prefs.budgetFileRootUri = ""
                prefs.habitFileLastModified = 0L
                prefs.habitFileRootUri = ""

                // MainActivity treats "firstOpenTime older than this install" as
                // an Android auto-backup restore and forces onboarding again.
                // FIRST_OPEN_TIME is deny-listed, but stamp now() so the check
                // cannot fire on the next cold start either.
                prefs.firstOpenTime = System.currentTimeMillis()

                readText(zip, HabitsCodec.FILE_NAME)?.let { HabitsCodec.import(context, it) }
                readText(zip, TasksCodec.FILE_NAME)?.let { TasksCodec.import(context, it) }
                // Older backups carry the old open_count_* prefs instead;
                // search folds those in on its next load.
                readText(zip, UsageCodec.FILE_NAME)?.let { UsageCodec.import(context, it) }

                written
            } finally {
                // Restore the mirrors even if an import threw, or the app would
                // run with config.json syncing silently disabled.
                AppConfigStore.resumeMirroring()
                BudgetStore.resumeMirroring()
            }

            // Force-read the restored config.json into Prefs. Also reloads the
            // habit registry, whose definitions live only there.
            val config = runCatching { AppConfigStore.refresh(context) }
                .onFailure { Log.w(TAG, "config.json refresh after restore failed", it) }
                .getOrNull()
            runCatching { BudgetStore.refresh(context) }
                .onFailure { Log.w(TAG, "budget.json refresh after restore failed", it) }

            // spents.db is derived from the finance JSON and deliberately not in
            // the archive, so it now describes the previous device's data.
            rebuildSpentsDatabase(context)

            Summary(
                manifest = manifest,
                safFilesWritten = safWritten,
                safFilesFailed = safEntries.size - safWritten,
                config = config,
            )
        }
    }

    /**
     * Gate the archive, then verify every entry's digest. Refusing an unknown
     * `version` or `encryption` outright is what allows a passphrase mode to be
     * added later without this build silently mangling one.
     */
    private fun validate(zip: ZipFile): BackupManifest {
        val manifestText = readText(zip, BackupManifest.FILE_NAME)
            ?: throw IncompatibleBackupException("This file isn't a CalmOS backup.")
        val manifest = runCatching { BackupManifest.fromJson(manifestText) }.getOrElse {
            throw IncompatibleBackupException("This backup's manifest is unreadable.")
        }

        if (manifest.version > BackupManifest.CURRENT_VERSION) {
            throw IncompatibleBackupException(
                "This backup was made by a newer version of CalmOS. Update the app and try again.",
            )
        }
        if (manifest.encryption != BackupManifest.ENCRYPTION_NONE) {
            throw IncompatibleBackupException(
                "This backup is encrypted (${manifest.encryption}) and this version can't open it.",
            )
        }

        manifest.entries.forEach { entry ->
            val zipEntry = zip.getEntry(entry.path)
                ?: throw IncompatibleBackupException("This backup is incomplete: ${entry.path} is missing.")
            val bytes = zip.getInputStream(zipEntry).use { it.readBytes() }
            if (entry.sha256.isNotBlank() && BackupArchiver.sha256(bytes) != entry.sha256) {
                throw IncompatibleBackupException("This backup is damaged: ${entry.path} failed its checksum.")
            }
        }
        return manifest
    }

    private fun readText(zip: ZipFile, path: String): String? {
        val entry = zip.getEntry(path) ?: return null
        return zip.getInputStream(entry).use { String(it.readBytes(), Charsets.UTF_8) }
    }

    private fun rebuildSpentsDatabase(context: Context) {
        runCatching {
            WorkManager.getInstance(context).enqueueUniqueWork(
                Constants.SPENTS_SYNC_REBUILD_NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SpentsSyncWorker>()
                    .setInputData(SpentsSyncWorker.rebuildData())
                    .build(),
            )
        }.onFailure { Log.w(TAG, "Could not enqueue spents rebuild", it) }
    }

    private const val TAG = "BackupRestorer"
}

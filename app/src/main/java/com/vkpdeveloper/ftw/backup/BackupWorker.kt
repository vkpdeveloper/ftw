package com.vkpdeveloper.ftw.backup

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vkpdeveloper.ftw.backup.auth.DriveAuthException
import com.vkpdeveloper.ftw.backup.drive.DriveException
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.config.BudgetStore
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CancellationException
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Daily unattended backup.
 *
 * Progress and results go into [Prefs] rather than WorkManager's `setProgress`,
 * because the Settings row has to be correct on a cold open hours after the run
 * finished — long after any `WorkInfo` is worth reading.
 */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        if (prefs.driveAccountEmail.isBlank()) return Result.success()

        // Both stores mirror Prefs to disk on a 500ms debounce, so a settings
        // change made moments ago may not be in config.json / budget.json yet.
        // Flush before reading the tree, or the archive silently lags the device.
        runCatching { AppConfigStore.snapshotNow(applicationContext) }
            .onFailure { Log.w(TAG, "config.json snapshot before backup failed", it) }
        runCatching { BudgetStore.snapshotNow(applicationContext) }
            .onFailure { Log.w(TAG, "budget.json snapshot before backup failed", it) }

        return try {
            // Not forced: BackupRepository compares the content hash and skips
            // the upload entirely when nothing changed, so an idle device costs
            // no network and no Drive quota.
            BackupRepository(applicationContext).backupNow(force = false)
            Result.success()
        } catch (error: DriveException) {
            if (error.isRetryable && runAttemptCount < MAX_ATTEMPTS) {
                Log.w(TAG, "Backup failed, will retry", error)
                Result.retry()
            } else {
                // A full Drive or a hard API rejection will not fix itself;
                // retrying on a 15-minute backoff would just burn battery.
                Log.w(TAG, "Backup failed permanently", error)
                Result.failure()
            }
        } catch (error: DriveAuthException) {
            // The grant is gone, or consent is needed again — and a worker has
            // no Activity to show a consent screen from. Retrying can't help;
            // the user has to reconnect from Settings.
            Log.w(TAG, "Drive authorization unavailable", error)
            Result.failure()
        } catch (cancellation: CancellationException) {
            // WorkManager stopped us (constraint lost, quota, system pressure).
            // Rethrow rather than reporting it as a failure — swallowing a
            // cancellation breaks structured concurrency and would mark a
            // perfectly healthy deferral as a failed backup.
            throw cancellation
        } catch (error: Throwable) {
            if (runAttemptCount < MAX_ATTEMPTS) {
                Log.w(TAG, "Backup failed, will retry", error)
                Result.retry()
            } else {
                Log.w(TAG, "Backup failed permanently", error)
                Result.failure()
            }
        }
        // No finally clearing a RUNNING status: BackupRepository already sets a
        // terminal status on every path it returns from, and the case this would
        // "fix" — the process being killed mid-upload — runs no finally anyway.
        // Stale RUNNING is handled where it's read, in BackupController.sync.
    }

    companion object {
        private const val TAG = "BackupWorker"
        private const val MAX_ATTEMPTS = 3

        /**
         * Enqueue (or cancel) the daily job to match the current sign-in and
         * toggle state. Safe to call repeatedly — [ExistingPeriodicWorkPolicy.KEEP]
         * means relaunching the launcher doesn't reset the 24-hour clock and
         * postpone the backup indefinitely.
         */
        fun schedule(context: Context) {
            val prefs = Prefs(context)
            val workManager = WorkManager.getInstance(context.applicationContext)
            if (prefs.driveAccountEmail.isBlank() || !prefs.backupDailyEnabled) {
                workManager.cancelUniqueWork(Constants.BACKUP_WORKER_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<BackupWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(millisUntilNextLocalHour(3), TimeUnit.MILLISECONDS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        // CONNECTED rather than UNMETERED: the archive is text and
                        // compresses to a few hundred KB, so waiting for wifi would
                        // strand mobile-only users with weeks-old backups.
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.MINUTES)
                .build()
            workManager.enqueueUniquePeriodicWork(
                Constants.BACKUP_WORKER_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        private fun millisUntilNextLocalHour(hour: Int): Long {
            val now = Calendar.getInstance()
            val target = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (before(now)) add(Calendar.DAY_OF_YEAR, 1)
            }
            return target.timeInMillis - now.timeInMillis
        }
    }
}

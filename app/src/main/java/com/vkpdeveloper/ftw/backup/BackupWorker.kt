package com.vkpdeveloper.ftw.backup

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.vkpdeveloper.ftw.R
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
 * Runs the backup — both the nightly one and the "Back up now" tap.
 *
 * Runs as a foreground service so an upload survives the user leaving the app,
 * and so the progress bar has somewhere to live. Progress and results are also
 * written to [Prefs], because the Settings row has to be right on a cold open
 * hours after the run finished, long after any `WorkInfo` is worth reading.
 */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val source: String get() = inputData.getString(KEY_SOURCE) ?: SOURCE_SCHEDULED

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(
        applicationContext.getString(R.string.backup_progress_preparing),
        percent = -1,
    )

    override suspend fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        if (prefs.driveAccountEmail.isBlank()) return Result.success()

        // The scheduled, manual and catch-up chains have separate unique names,
        // so WorkManager will not dedupe between them — two could otherwise run
        // at once, uploading the same archive twice, racing each other's prune,
        // and fighting over one notification id. Whoever gets here second just
        // steps aside: the work is already being done.
        if (!running.compareAndSet(false, true)) {
            Log.i(TAG, "Another backup is already running; skipping this one")
            return Result.success()
        }

        try {
            return runBackup(prefs)
        } finally {
            running.set(false)
        }
    }

    private suspend fun runBackup(prefs: Prefs): Result {
        // Ask to run in the foreground. Best-effort: a device that refuses
        // (background-start limits, notifications denied) should still get its
        // backup, just without the progress row. WorkManager falls back to a
        // plain job, which the system may cut off at 10 minutes — that surfaces
        // as a cancellation and is rescheduled, not lost.
        runCatching { setForeground(getForegroundInfo()) }
            .onFailure { Log.w(TAG, "Continuing without a foreground notification", it) }

        // Both stores mirror Prefs to disk on a 500ms debounce, so a settings
        // change made moments ago may not be in config.json / budget.json yet.
        // Flush before reading the tree, or the archive silently lags the device.
        runCatching { AppConfigStore.snapshotNow(applicationContext) }
            .onFailure { Log.w(TAG, "config.json snapshot before backup failed", it) }
        runCatching { BudgetStore.snapshotNow(applicationContext) }
            .onFailure { Log.w(TAG, "budget.json snapshot before backup failed", it) }

        return try {
            // A manual tap should always produce an upload. The nightly run
            // compares the content hash and skips entirely when nothing changed,
            // so an idle device costs no network and no Drive quota.
            BackupRepository(applicationContext)
                .backupNow(force = source == SOURCE_MANUAL, onProgress = ::updateProgress)
            prefs.backupLastSuccessDay = today()
            BackupNotifier.clearFailure(applicationContext)
            Result.success()
        } catch (error: DriveException) {
            if (error.isRetryable && runAttemptCount < MAX_ATTEMPTS) {
                Log.w(TAG, "Backup failed, will retry", error)
                Result.retry()
            } else {
                // A full Drive or a hard API rejection will not fix itself;
                // retrying on a 15-minute backoff would just burn battery.
                Log.w(TAG, "Backup failed permanently", error)
                giveUpForNow(error.userMessage())
            }
        } catch (error: DriveAuthException) {
            // The grant is gone, or consent is needed again — and a worker has
            // no Activity to show a consent screen from. Retrying can't help;
            // the user has to reconnect from Settings.
            Log.w(TAG, "Drive authorization unavailable", error)
            giveUpForNow(error.message.orEmpty())
        } catch (cancellation: CancellationException) {
            // WorkManager stopped us (constraint lost, quota, system pressure).
            // Rethrow rather than reporting it as a failure — swallowing a
            // cancellation breaks structured concurrency and would mark a
            // perfectly healthy deferral as a failed backup. WorkManager
            // re-runs the job once its constraints hold again.
            throw cancellation
        } catch (error: Throwable) {
            if (runAttemptCount < MAX_ATTEMPTS) {
                Log.w(TAG, "Backup failed, will retry", error)
                Result.retry()
            } else {
                Log.w(TAG, "Backup failed permanently", error)
                giveUpForNow(error.message.orEmpty())
            }
        } finally {
            BackupNotifier.clearProgress(applicationContext)
        }
        // No finally clearing a RUNNING status: BackupRepository already sets a
        // terminal status on every path it returns from, and the case this would
        // "fix" — the process being killed mid-upload — runs no finally anyway.
        // Stale RUNNING is handled where it's read, in BackupController.sync.
    }

    /**
     * Stop attempting today, tell the user why, and leave a catch-up armed.
     *
     * Returning `failure()` from periodic work ends only this occurrence, not
     * the schedule — but that would mean no further attempt until tomorrow's
     * 3am. The catch-up window closes that gap.
     */
    private fun giveUpForNow(message: String): Result {
        // Always say something. Plenty of throwables carry a null message, and
        // silently giving up on the day's backup is the one outcome the user
        // must never be left to discover on their own.
        BackupNotifier.showFailure(
            applicationContext,
            message.ifBlank { applicationContext.getString(R.string.backup_failed_generic) },
        )
        // Not from the catch-up chain itself: enqueueUniqueWork(REPLACE) would
        // cancel the very worker running this line.
        if (source != SOURCE_CATCH_UP) scheduleCatchUp(applicationContext)
        return Result.failure()
    }

    /**
     * Repaint the progress bar. Posts the notification directly rather than
     * going through `setForeground` — this is called from a non-suspending
     * upload callback, and re-notifying the same id updates the row the
     * foreground service is already showing.
     */
    private fun updateProgress(percent: Int) {
        val text = if (percent in 0..99) {
            applicationContext.getString(R.string.backup_progress_uploading, percent)
        } else {
            applicationContext.getString(R.string.backup_progress_finishing)
        }
        BackupNotifier.showProgress(applicationContext, text, percent)
    }

    private fun foregroundInfo(text: String, percent: Int): ForegroundInfo {
        val notification = BackupNotifier.progressNotification(applicationContext, text, percent)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                BackupNotifier.PROGRESS_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(BackupNotifier.PROGRESS_NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "BackupWorker"
        private const val MAX_ATTEMPTS = 3

        private const val KEY_SOURCE = "source"
        private const val SOURCE_SCHEDULED = "scheduled"
        private const val SOURCE_MANUAL = "manual"
        private const val SOURCE_CATCH_UP = "catch_up"

        /** Retry window after a day's attempts have been exhausted. */
        private const val CATCH_UP_DELAY_HOURS = 4L

        /**
         * Guards against the three unique-work chains (scheduled, manual,
         * catch-up) overlapping — WorkManager only dedupes within a name, and
         * they all share one process and one progress notification id.
         */
        private val running = java.util.concurrent.atomic.AtomicBoolean(false)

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
                workManager.cancelUniqueWork(Constants.BACKUP_CATCHUP_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<BackupWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(millisUntilNextLocalHour(3), TimeUnit.MILLISECONDS)
                .setConstraints(constraints())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.MINUTES)
                .build()
            workManager.enqueueUniquePeriodicWork(
                Constants.BACKUP_WORKER_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        /** "Back up now". Runs through the worker so it survives leaving the screen. */
        fun runNow(context: Context) {
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                Constants.BACKUP_ONESHOT_NAME,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<BackupWorker>()
                    .setInputData(workDataOf(KEY_SOURCE to SOURCE_MANUAL))
                    .setConstraints(
                        // Network only. A manual tap is an explicit instruction,
                        // so a low battery shouldn't silently defer it.
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build(),
                    )
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                    .build(),
            )
        }

        /**
         * Try again in a few hours if today still has no backup.
         *
         * WorkManager already handles the *deferred* case on its own: a run that
         * comes due on a low battery stays enqueued and fires once the battery
         * recovers or the phone goes on charge. This covers the other case —
         * attempts that ran and failed — so a bad afternoon doesn't cost the
         * whole day.
         */
        fun scheduleCatchUp(context: Context) {
            enqueueCatchUp(context, delayHours = CATCH_UP_DELAY_HOURS)
        }

        /**
         * Called on launcher start. If today has no successful backup yet and
         * the nightly slot has already passed, try now rather than waiting for
         * tomorrow — this is what rescues a phone that was off or flat at 3am.
         */
        fun catchUpIfMissed(context: Context) {
            val prefs = Prefs(context)
            if (prefs.driveAccountEmail.isBlank() || !prefs.backupDailyEnabled) return
            if (prefs.backupLastSuccessDay == today()) return
            if (Calendar.getInstance().get(Calendar.HOUR_OF_DAY) < 3) return
            // No delay, and REPLACE so a catch-up already parked on a 4-hour
            // timer gives way. The user is holding the phone with the screen on
            // — there is no better moment to run than right now.
            enqueueCatchUp(context, delayHours = 0L)
        }

        private fun enqueueCatchUp(context: Context, delayHours: Long) {
            val request = OneTimeWorkRequestBuilder<BackupWorker>()
                .setInputData(workDataOf(KEY_SOURCE to SOURCE_CATCH_UP))
                .setConstraints(constraints())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.MINUTES)
                .apply { if (delayHours > 0L) setInitialDelay(delayHours, TimeUnit.HOURS) }
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                Constants.BACKUP_CATCHUP_NAME,
                // Only ever one catch-up pending, always the newest.
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        private fun constraints() = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            // CONNECTED rather than UNMETERED: the archive is text and
            // compresses to a few hundred KB, so waiting for wifi would
            // strand mobile-only users with weeks-old backups.
            .setRequiresBatteryNotLow(true)
            .build()

        /** Local calendar day as yyyyDDD, for "has today been backed up?". */
        private fun today(): Int {
            val now = Calendar.getInstance()
            return now.get(Calendar.YEAR) * 1000 + now.get(Calendar.DAY_OF_YEAR)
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

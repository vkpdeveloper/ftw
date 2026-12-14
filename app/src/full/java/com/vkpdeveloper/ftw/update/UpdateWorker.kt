package com.vkpdeveloper.ftw.update

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.vkpdeveloper.ftw.data.Prefs
import java.util.concurrent.TimeUnit

/**
 * Every [UpdatePolicy.PERIODIC_HOURS] hours, with a network:
 * [AppUpdater.automatic]. A run with [KEY_NOTIFY_ONLY] only posts the
 * notification that was held back while the phone was busy.
 */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!AppUpdater.selfUpdating || !Prefs(context).updateAutoCheck) return Result.success()
        AppUpdater.restore(context)
        if (inputData.getBoolean(KEY_NOTIFY_ONLY, false)) AppUpdater.notifyIfNew(context)
        else AppUpdater.automatic(context)
        return Result.success()
    }

    companion object {
        /** Named for its period: KEEP never changes a scheduled period, so a new one needs a new name. */
        private const val PERIODIC = "app-update-check-4h"
        /** The twice-a-day schedule older versions set up. */
        private const val LEGACY_PERIODIC = "app-update-check"
        private const val NOTIFY = "app-update-notify"
        private const val KEY_NOTIFY_ONLY = "notify_only"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<UpdateWorker>(UpdatePolicy.PERIODIC_HOURS, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(1, TimeUnit.HOURS)
                .build()
            val work = WorkManager.getInstance(context)
            work.cancelUniqueWork(LEGACY_PERIODIC)
            work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            val work = WorkManager.getInstance(context)
            work.cancelUniqueWork(PERIODIC)
            work.cancelUniqueWork(LEGACY_PERIODIC)
            work.cancelUniqueWork(NOTIFY)
        }

        /** Tries the "ready" notification again once the share, call or transfer is likely over. */
        fun notifyLater(context: Context) {
            val request = OneTimeWorkRequestBuilder<UpdateWorker>()
                .setInitialDelay(20, TimeUnit.MINUTES)
                .setInputData(workDataOf(KEY_NOTIFY_ONLY to true))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NOTIFY, ExistingWorkPolicy.REPLACE, request)
        }
    }
}

package com.vkpdeveloper.ftw.finance.spents

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vkpdeveloper.ftw.data.Constants
import java.util.concurrent.TimeUnit

/**
 * Background worker that reconciles canonical weekly JSON files into the
 * Spents Room cache.
 *
 * Modes (via input data):
 *  - none / [MODE_ALL]    → reconcile every week file (default).
 *  - [MODE_WEEK]          → reconcile only the week given by [KEY_WEEK_START].
 *  - [MODE_REBUILD]       → wipe Room and rebuild from scratch.
 */
class SpentsSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repo = SpentsRepository(applicationContext)
        return try {
            when (val mode = inputData.getString(KEY_MODE) ?: MODE_ALL) {
                MODE_REBUILD -> {
                    repo.rebuildAll()
                    Result.success()
                }
                MODE_WEEK -> {
                    val weekStart = inputData.getString(KEY_WEEK_START)
                    if (weekStart.isNullOrBlank()) {
                        repo.syncAll()
                    } else {
                        repo.syncWeek(weekStart)
                    }
                    Result.success()
                }
                MODE_ALL -> {
                    repo.syncAll()
                    Result.success()
                }
                else -> {
                    // Unknown mode — fall back to a full reconcile rather than failing.
                    repo.syncAll()
                    Result.success()
                }
            }
        } catch (t: Throwable) {
            t.printStackTrace()
            Result.retry()
        }
    }

    companion object {
        const val KEY_MODE = "mode"
        const val KEY_WEEK_START = "weekStart"

        const val MODE_ALL = "all"
        const val MODE_WEEK = "week"
        const val MODE_REBUILD = "rebuild"

        /**
         * Safety net only: every logged spend already syncs its week, and the
         * Spending page syncs when opened, so once a day is enough. UPDATE moves
         * existing installs off the old 6 h interval without resetting its timing.
         */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<SpentsSyncWorker>(24, TimeUnit.HOURS)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                Constants.SPENTS_SYNC_WORKER_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }

        fun weekData(weekStart: String): Data = Data.Builder()
            .putString(KEY_MODE, MODE_WEEK)
            .putString(KEY_WEEK_START, weekStart)
            .build()

        fun rebuildData(): Data = Data.Builder()
            .putString(KEY_MODE, MODE_REBUILD)
            .build()
    }
}

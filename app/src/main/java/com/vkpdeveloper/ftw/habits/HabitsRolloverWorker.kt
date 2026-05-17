package com.vkpdeveloper.ftw.habits

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Daily worker that runs at the 4 AM "habit day" boundary and asks
 * [HabitsRepository] to settle yesterday's state for every enabled habit.
 *
 * This is the path that:
 *  - materialises GRACED check-ins for missed days,
 *  - executes hard resets after a second consecutive miss, and
 *  - rolls a completed 21-day cycle into a fresh one.
 *
 * The repository's evaluation is also called eagerly on home-screen render
 * and on every tap, so the UI never *waits* for this worker — it just
 * guarantees the mirror file and runtime stay current even when the user
 * doesn't open the app for several days.
 */
class HabitsRolloverWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            // Lazy-load registry; warmUp is fire-and-forget so we explicitly
            // reload here to be sure we evaluate against the latest config.
            HabitsRegistry.reload(applicationContext)
            val repo = HabitsRepository(applicationContext)
            repo.pruneOrphans()
            repo.evaluateAll()
            Result.success()
        } catch (t: Throwable) {
            t.printStackTrace()
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_NAME = "habits-rollover"

        /**
         * Schedule (or reschedule) the daily rollover so the next run lands
         * just after the next 04:00 boundary, then repeats every 24h.
         */
        fun schedule(context: Context) {
            val now = System.currentTimeMillis()
            val nextAt = HabitDay.nextRolloverAfter(now)
            val initialDelay = (nextAt - now).coerceAtLeast(0L)

            val req = PeriodicWorkRequestBuilder<HabitsRolloverWorker>(
                24L, TimeUnit.HOURS,
            )
                .setInitialDelay(initialDelay, TimeUnit.MILLISECONDS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                        .build()
                )
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                req,
            )
        }
    }
}

package com.vkpdeveloper.ftw.wellbeing

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.vkpdeveloper.ftw.helper.DeepModeManager
import java.util.concurrent.TimeUnit

/**
 * Ends a timed deep mode session when its time is up. WorkManager may run it
 * a little late while the phone dozes; home also ends a due session when it
 * comes back, so the timer never shows past zero.
 */
class DeepModeEndWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        DeepModeManager.endIfDue(applicationContext)
        return Result.success()
    }

    companion object {
        private const val NAME = "deep_mode_end"

        fun schedule(context: Context, endsAt: Long) {
            val delay = (endsAt - System.currentTimeMillis()).coerceAtLeast(0L)
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<DeepModeEndWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build(),
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}

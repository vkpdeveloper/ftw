package com.vkpdeveloper.ftw.briefs

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * One FTW notification at the evening time. Tapping it opens home, which
 * shows the wrap-up sheet (it is due from that time on). Reschedules itself
 * for the next evening while the setting is on.
 */
class EveningWrapWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!Prefs(context).lifeConfig.eveningWrap) return Result.success()
        if (EveningWrap.due(context)) notify(context)
        schedule(context)
        return Result.success()
    }

    companion object {
        private const val WORK = "evening_wrap"
        private const val CHANNEL = "evening_wrap"
        private const val NOTIFICATION_ID = 0x3E7A

        fun sync(context: Context) {
            if (Prefs(context).lifeConfig.eveningWrap) schedule(context)
            else WorkManager.getInstance(context).cancelUniqueWork(WORK)
        }

        private fun schedule(context: Context, now: Long = System.currentTimeMillis()) {
            val at = Prefs(context).lifeConfig.eveningAt
            val next = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, at / 60)
                set(Calendar.MINUTE, at % 60)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= now + 60_000) add(Calendar.DAY_OF_YEAR, 1)
            }.timeInMillis
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<EveningWrapWorker>().setInitialDelay(next - now, TimeUnit.MILLISECONDS).build(),
            )
        }

        private fun notify(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "Evening wrap-up", NotificationManager.IMPORTANCE_DEFAULT))
            }
            val open = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            manager.notify(
                NOTIFICATION_ID,
                NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("Wrap up today")
                    .setContentText("What got done, what moves to tomorrow, one line about the day.")
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build(),
            )
        }
    }
}

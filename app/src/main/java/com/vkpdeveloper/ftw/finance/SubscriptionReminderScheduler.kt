package com.vkpdeveloper.ftw.finance

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.util.Calendar

object SubscriptionReminderScheduler {

    private const val REQUEST_CODE = 0x5B5C1

    fun schedule(context: Context) {
        val next = nextMorningMillis() ?: return
        val am = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.setWindow(
            AlarmManager.RTC_WAKEUP,
            next,
            60 * 60 * 1000L,
            pendingIntent(context.applicationContext)
        )
    }

    fun cancel(context: Context) {
        val am = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pendingIntent(context.applicationContext))
    }

    private fun nextMorningMillis(): Long? {
        val cal = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 8)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, SubscriptionReminderReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}

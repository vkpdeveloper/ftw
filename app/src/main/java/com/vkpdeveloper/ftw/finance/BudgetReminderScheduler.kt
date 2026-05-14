package com.vkpdeveloper.ftw.finance

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.vkpdeveloper.ftw.data.Prefs
import java.util.Calendar

/**
 * Schedules the investment-day pop-up alarms.
 *
 * The investment day is read from Prefs.budgetReminderDay (1..28). On that day
 * we want to fire 4 light pop-ups across the morning so the user keeps seeing
 * the nudge when they pick up the phone.
 */
object BudgetReminderScheduler {

    // morning slots, 24h. Picking 4 reasonable times — first thing, mid-morning,
    // noon, early afternoon — gives the user multiple touch-points without being noisy.
    val REMINDER_HOURS = intArrayOf(8, 10, 12, 14)
    private const val REQUEST_CODE = 0xB0D6E

    fun schedule(context: Context) {
        val prefs = Prefs(context.applicationContext)
        if (!prefs.budgetReminderEnabled) return
        val nextTrigger = nextTriggerMillis(prefs.budgetReminderDay) ?: return
        setAlarm(context.applicationContext, nextTrigger)
    }

    fun cancel(context: Context) {
        val alarmManager = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(pendingIntent(context.applicationContext))
    }

    /**
     * Compute the next time the reminder should fire.
     * Iterates the reminder day across this/next/the month after, for each
     * morning slot, and returns the first one strictly in the future.
     */
    fun nextTriggerMillis(reminderDay: Int): Long? {
        if (reminderDay !in 1..28) return null
        val now = System.currentTimeMillis()
        for (monthOffset in 0..2) {
            for (hour in REMINDER_HOURS) {
                val cal = Calendar.getInstance().apply {
                    add(Calendar.MONTH, monthOffset)
                    set(Calendar.DAY_OF_MONTH, reminderDay)
                    set(Calendar.HOUR_OF_DAY, hour)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                if (cal.timeInMillis > now) return cal.timeInMillis
            }
        }
        return null
    }

    private fun setAlarm(context: Context, triggerAtMillis: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        // setAndAllowWhileIdle is inexact (~few minutes) but does not require
        // SCHEDULE_EXACT_ALARM, keeping the launcher's permission footprint minimal.
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            triggerAtMillis,
            pendingIntent(context)
        )
    }

    private fun pendingIntent(context: Context): PendingIntent {
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, BudgetReminderReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

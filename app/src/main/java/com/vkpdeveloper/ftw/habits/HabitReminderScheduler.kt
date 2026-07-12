package com.vkpdeveloper.ftw.habits

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.util.Calendar

/**
 * Schedules the "must be done before" reminder alarms — one alarm per habit
 * that has [HabitDefinition.doneBy] set.
 *
 * The alarm fires at the habit's doneBy time on its next scheduled day; the
 * receiver checks whether the habit is already marked and only notifies when
 * it isn't, then re-arms the next occurrence. [scheduleAll] is safe to call
 * repeatedly (app start, boot, editor save) — each call recomputes every
 * habit's next trigger and cancels alarms for habits that no longer qualify.
 *
 * Mirrors [com.vkpdeveloper.ftw.finance.BudgetReminderScheduler]: inexact
 * `setAndAllowWhileIdle` so no SCHEDULE_EXACT_ALARM permission is needed.
 */
object HabitReminderScheduler {

    const val EXTRA_HABIT_ID = "habitId"

    /** Recompute + re-arm alarms for every habit; cancel the rest. */
    fun scheduleAll(context: Context) {
        val app = context.applicationContext
        for (habit in HabitsRegistry.snapshot()) {
            schedule(app, habit)
        }
    }

    /** Arm (or clear) the single alarm for [habit]. */
    fun schedule(context: Context, habit: HabitDefinition) {
        val app = context.applicationContext
        val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(app, habit.id)
        val next = if (habit.enabled) nextTriggerMillis(habit) else null
        if (next == null) {
            alarmManager.cancel(pi)
            return
        }
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
    }

    fun cancel(context: Context, habitId: String) {
        val app = context.applicationContext
        val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(pendingIntent(app, habitId))
    }

    /**
     * The next future occurrence of [HabitDefinition.doneBy] on a day the
     * habit is scheduled and has started, or null when doneBy is unset.
     * Looks at most 8 days ahead — enough to clear any daysOfWeek gap.
     */
    fun nextTriggerMillis(
        habit: HabitDefinition,
        now: Long = System.currentTimeMillis(),
    ): Long? {
        val doneBy = habit.doneBy?.takeIf { HabitDefinition.isValidDoneBy(it) } ?: return null
        val (hour, minute) = doneBy.split(":").map { it.toInt() }
        val today = HabitDay.today(now)
        for (offset in 0..8) {
            val date = HabitDay.addDays(today, offset)
            if (date < habit.startDate) continue
            if (!HabitDay.isScheduled(date, habit.daysOfWeek)) continue
            val cal = HabitDay.parseAtNoon(date).apply {
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (cal.timeInMillis > now) return cal.timeInMillis
        }
        return null
    }

    private fun pendingIntent(context: Context, habitId: String): PendingIntent {
        val intent = Intent(context, HabitReminderReceiver::class.java).apply {
            putExtra(EXTRA_HABIT_ID, habitId)
        }
        // One alarm slot per habit: request code derived from the id so
        // re-arming replaces the previous alarm instead of stacking.
        return PendingIntent.getBroadcast(
            context,
            habitId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

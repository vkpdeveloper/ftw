package com.vkpdeveloper.ftw.habits

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Fires at a habit's "must be done before" time. If the habit is still
 * unmarked for today, posts a personalized nudge; either way, re-arms the
 * alarm for the habit's next occurrence.
 */
class HabitReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        val habitId = intent?.getStringExtra(HabitReminderScheduler.EXTRA_HABIT_ID) ?: return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Fresh process after Doze/boot may not have the registry yet.
                HabitsRegistry.reload(app)
                val habit = HabitsRegistry.byId(habitId) ?: return@launch
                if (habit.enabled && habit.doneBy != null) {
                    val today = HabitDay.today()
                    if (HabitDay.isScheduled(today, habit.daysOfWeek) && today >= habit.startDate) {
                        val display = HabitsRepository(app).evaluate(habitId, today)
                        if (display != null && !display.isDoneToday && display.canTapToday) {
                            notify(app, habit, display.streakInCycle)
                        }
                    }
                }
                HabitReminderScheduler.schedule(app, habit)
            } finally {
                pending.finish()
            }
        }
    }

    private fun notify(context: Context, habit: HabitDefinition, streak: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureChannel(context, nm)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            habit.id.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val (title, message) = personalizedCopy(habit.name, streak)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()

        // Per-habit id so two habits with the same deadline don't clobber
        // each other's notification.
        nm.notify(NOTIFICATION_ID_BASE + (habit.id.hashCode() and 0xFFFF), notification)
    }

    /**
     * A gentle, habit-specific nudge. Deterministic per (habit, day) so the
     * copy varies across days but never flickers within one.
     */
    private fun personalizedCopy(name: String, streak: Int): Pair<String, String> {
        val title = "done with \"$name\" today?"
        val variants = listOf(
            "your \"$name\" time is here. a small step today keeps the chain alive.",
            "quick check-in — did \"$name\" happen today? there's still time.",
            "\"$name\" is waiting for you. tap it done once you've finished.",
            "no pressure — but today's \"$name\" isn't marked yet.",
        )
        val streakLine = when {
            streak >= 15 -> " you're $streak days into the cycle — so close."
            streak >= 5 -> " $streak days strong this cycle."
            else -> ""
        }
        val idx = (name.hashCode() xor HabitDay.today().hashCode()).let { (it % variants.size + variants.size) % variants.size }
        return title to variants[idx] + streakLine
    }

    private fun ensureChannel(context: Context, nm: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Habit reminders",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Nudges when a habit isn't done by its \"must be done before\" time"
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "habit_reminder_channel"
        private const val NOTIFICATION_ID_BASE = 0x4AB17
    }
}

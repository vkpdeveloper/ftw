package com.vkpdeveloper.ftw.homeline

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.vkpdeveloper.ftw.R

/**
 * "Remind me in 10 min" on an event line. Inexact like the habit reminders,
 * so no exact-alarm permission: Android may deliver it a little late. One
 * alarm per event; asking again moves it.
 */
object EventReminder {
    const val DELAY_MS = 10 * 60_000L

    private const val EXTRA_EVENT_ID = "eventId"
    private const val EXTRA_TITLE = "title"
    private const val EXTRA_BEGIN = "begin"
    private const val EXTRA_END = "end"

    /** Arms the reminder and returns when it fires. */
    fun schedule(context: Context, line: EventLine, now: Long = System.currentTimeMillis()): Long {
        val at = now + DELAY_MS
        val alarms = context.getSystemService(AlarmManager::class.java)
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pendingIntent(context, line))
        return at
    }

    private fun pendingIntent(context: Context, line: EventLine): PendingIntent {
        val intent = Intent(context, EventReminderReceiver::class.java)
            .putExtra(EXTRA_EVENT_ID, line.eventId)
            .putExtra(EXTRA_TITLE, line.title)
            .putExtra(EXTRA_BEGIN, line.begin)
            .putExtra(EXTRA_END, line.end)
        return PendingIntent.getBroadcast(
            context,
            line.eventId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    internal fun lineFrom(intent: Intent): EventLine? {
        val title = intent.getStringExtra(EXTRA_TITLE) ?: return null
        return EventLine(
            eventId = intent.getLongExtra(EXTRA_EVENT_ID, 0L),
            title = title,
            begin = intent.getLongExtra(EXTRA_BEGIN, 0L),
            end = intent.getLongExtra(EXTRA_END, 0L),
            location = "",
        )
    }

    const val CHANNEL_ID = "event_reminders"
}

class EventReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val line = EventReminder.lineFrom(intent) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(EventReminder.CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(EventReminder.CHANNEL_ID, "Event reminders", NotificationManager.IMPORTANCE_HIGH),
            )
        }
        val open = PendingIntent.getActivity(
            context,
            line.eventId.hashCode(),
            NextEvent.openIntent(line),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = NextEvent.whenText(context, line.begin, System.currentTimeMillis())
        val notification = NotificationCompat.Builder(context, EventReminder.CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(line.title)
            .setContentText(text.replaceFirstChar { it.uppercase() })
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        nm.notify(NOTIFICATION_ID_BASE + (line.eventId.hashCode() and 0xFFFF), notification)
    }

    private companion object {
        const val NOTIFICATION_ID_BASE = 0x5E000
    }
}

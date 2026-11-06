package com.vkpdeveloper.ftw.reminders

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.GeofencingEvent
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.tasks.TasksRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Alarm, geofence and notification-button events for [Reminders]. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val id = intent.getStringExtra(EXTRA_ID)
        when (intent.action) {
            ACTION_FIRE -> id?.let { ReminderNotifier.fire(app, it) }
            ACTION_PLACE -> {
                val event = GeofencingEvent.fromIntent(intent) ?: return
                if (event.hasError()) return
                event.triggeringGeofences.orEmpty()
                    .map { it.requestId }
                    .filter { it.startsWith(Reminders.GEOFENCE_PREFIX) }
                    .forEach { ReminderNotifier.fire(app, it.removePrefix(Reminders.GEOFENCE_PREFIX)) }
            }
            ACTION_DONE -> {
                val reminder = id?.let { Reminders.byId(app, it) } ?: return
                ReminderNotifier.cancel(app, reminder.id)
                Reminders.remove(app, reminder.id)
                val taskId = reminder.taskId ?: return
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val repo = TasksRepository(app)
                        if (reminder.taskDate != null) repo.setDone(taskId, true, reminder.taskDate) else repo.setDone(taskId, true)
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_LATER -> {
                val reminder = id?.let { Reminders.byId(app, it) } ?: return
                ReminderNotifier.cancel(app, reminder.id)
                Reminders.add(app, reminder.copy(at = System.currentTimeMillis() + LATER_MS, place = null))
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "com.vkpdeveloper.ftw.reminders.FIRE"
        const val ACTION_PLACE = "com.vkpdeveloper.ftw.reminders.PLACE"
        const val ACTION_DONE = "com.vkpdeveloper.ftw.reminders.DONE"
        const val ACTION_LATER = "com.vkpdeveloper.ftw.reminders.LATER"
        const val EXTRA_ID = "id"
        private const val LATER_MS = 60 * 60 * 1000L
    }
}

/** Posts a reminder as an FTW notification with Done and Later. */
object ReminderNotifier {
    fun fire(context: Context, id: String) {
        val reminder = Reminders.byId(context, id) ?: return
        // A place reminder fires once; Later turns it into a time.
        if (reminder.place != null) Reminders.remove(context, id) else Reminders.add(context, reminder.copy(at = null))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH))
        }
        val open = reminder.pkg?.let { context.packageManager.getLaunchIntentForPackage(it) }
            ?: Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val text = reminder.detail.ifBlank {
            reminder.place?.let { if (it.leaving) "You left ${it.label}." else "You're at ${it.label}." }.orEmpty()
        }
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(reminder.title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, id.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .addAction(0, "Done", button(context, ReminderReceiver.ACTION_DONE, id))
            .addAction(0, "Later", button(context, ReminderReceiver.ACTION_LATER, id))
            .build()
        manager.notify(TAG, id.hashCode(), notification)
    }

    fun cancel(context: Context, id: String) {
        context.getSystemService(NotificationManager::class.java).cancel(TAG, id.hashCode())
    }

    private fun button(context: Context, action: String, id: String) = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, ReminderReceiver::class.java).setAction(action).setData(Uri.parse("ftw-reminder://$id")).putExtra(ReminderReceiver.EXTRA_ID, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private const val CHANNEL = "reminders"
    private const val TAG = "reminder"
}

package com.vkpdeveloper.ftw.notifications

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.actions.ActionsSettings
import com.vkpdeveloper.ftw.assistant.AssistantHandoff
import com.vkpdeveloper.ftw.otp.OtpOnHome
import org.json.JSONObject
import java.util.Calendar

/**
 * Deliver in batches (N36). Outside the chosen times, a notification that
 * can wait is snoozed until the next one; Android posts it again by itself
 * then, so nothing is lost if FTW stops. At each time FTW posts one
 * notification ("14 from 6 apps") that opens the Notifications view.
 *
 * Calls, alarms, codes, starred people, ongoing ones and whatever
 * [LetThrough] lets through always arrive right away. Times are inexact on
 * purpose (a ten minute window), like reminders.
 */
object NotificationBatches {
    fun onPosted(service: NotificationListenerService, sbn: StatusBarNotification) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val times = ActionsSettings(service).config.batchTimes
        if (times.isEmpty()) return
        val held = store(service)
        val now = System.currentTimeMillis()
        val until = held.getString(sbn.key, null)?.let { runCatching { JSONObject(it).optLong("until") }.getOrNull() }
        // Back from its batch (or updated after): let it show. The key stays
        // until the batch notification counts it, which can come a little later.
        if (until != null && now >= until - BACK_SLACK_MS) return
        if (rightAway(service, sbn)) return
        val next = nextWindow(now, times) ?: return
        if (next - now < MIN_HOLD_MS) return
        if (runCatching { service.snoozeNotification(sbn.key, next - now) }.isFailure) return
        val title = sbn.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = sbn.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        held.edit {
            putString(sbn.key, JSONObject().put("until", next).put("pkg", sbn.packageName).put("title", title).put("text", text).toString())
        }
    }

    private fun rightAway(context: Context, sbn: StatusBarNotification): Boolean {
        val notification = sbn.notification
        if (sbn.packageName == context.packageName || !sbn.isClearable || sbn.isOngoing) return true
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return true
        if (notification.category in RIGHT_AWAY_CATEGORIES) return true
        if (notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return true
        if (OtpOnHome.codeIn(notification) != null) return true
        if (LetThrough.keeps(context, sbn)) return true
        return senderOf(context, notification.people()) == DndHiding.Sender.STARRED
    }

    /** The first chosen time after [now], today or tomorrow. Null with no valid times. */
    internal fun nextWindow(now: Long, times: List<String>): Long? = times.mapNotNull { time ->
        val (hour, minute) = time.split(':').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return@mapNotNull null
        val at = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (at.timeInMillis <= now) at.add(Calendar.DAY_OF_YEAR, 1)
        at.timeInMillis
    }.minOrNull()

    /** Sets the alarm for the next time, or clears it when batches are off. */
    fun arm(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val pending = PendingIntent.getBroadcast(
            context, REQUEST, Intent(context, BatchReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val next = nextWindow(System.currentTimeMillis(), ActionsSettings(context).config.batchTimes)
        if (next == null) {
            alarms.cancel(pending)
            return
        }
        alarms.setWindow(AlarmManager.RTC_WAKEUP, next, WINDOW_MS, pending)
    }

    /** One notification for what came back at this time. */
    fun deliver(context: Context) {
        val held = store(context)
        val now = System.currentTimeMillis()
        val due = held.all.mapNotNull { (key, value) ->
            runCatching { JSONObject(value as String) }.getOrNull()?.takeIf { it.optLong("until") <= now + WINDOW_MS }?.let { key to it }
        }
        held.edit { due.forEach { remove(it.first) } }
        arm(context)
        if (due.isEmpty()) return
        val apps = due.map { it.second.optString("pkg") }.distinct().size
        val first = due.maxByOrNull { it.second.optLong("until") }!!.second
        val title = "${due.size} from $apps ${if (apps == 1) "app" else "apps"}"
        val text = listOf(first.optString("title"), first.optString("text")).filter { it.isNotBlank() }.joinToString(": ")
        post(context, title, text)
    }

    private fun post(context: Context, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Batches", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = PendingIntent.getActivity(
            context, REQUEST, AssistantHandoff.intent(context, AssistantHandoff.NOTIFICATIONS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    private fun store(context: Context) = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)

    private val RIGHT_AWAY_CATEGORIES = setOf(
        Notification.CATEGORY_CALL,
        Notification.CATEGORY_ALARM,
        Notification.CATEGORY_REMINDER,
        Notification.CATEGORY_EVENT,
        Notification.CATEGORY_NAVIGATION,
        Notification.CATEGORY_TRANSPORT,
        Notification.CATEGORY_STOPWATCH,
    )
    private const val STORE = "ftw_notification_batches"
    private const val CHANNEL = "batches"
    private const val NOTIFICATION_ID = 0xBA7C
    private const val REQUEST = 7302
    private const val WINDOW_MS = 10 * 60 * 1000L
    private const val MIN_HOLD_MS = 2 * 60 * 1000L
    private const val BACK_SLACK_MS = 60 * 1000L
}

class BatchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        NotificationBatches.deliver(context)
    }
}

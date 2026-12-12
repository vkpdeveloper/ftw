package com.vkpdeveloper.ftw.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.assistant.AssistantHandoff

/**
 * "CalmOS X is ready to install". Quiet (no sound), once per version. A tap
 * opens Settings > Updates and starts the install there, where Android asks
 * to confirm; nothing installs from the notification itself.
 */
object UpdateNotifier {
    private const val CHANNEL_ID = "updates_channel"
    private const val NOTIFICATION_ID = 0x0FD47E

    /** False when notifications are off for CalmOS, so it can be shown later. */
    fun showReady(context: Context, manifest: UpdateManifest): Boolean {
        if (!canPost(context)) return false
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            AssistantHandoff.intent(context, AssistantHandoff.UPDATE_INSTALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(context.getString(R.string.updates_ready_notification, manifest.version))
            .setContentText(context.getString(R.string.updates_ready_notification_text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        return runCatching { manager(context).notify(NOTIFICATION_ID, notification) }.isSuccess
    }

    fun clear(context: Context) {
        manager(context).cancel(NOTIFICATION_ID)
    }

    private fun manager(context: Context): NotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return manager(context).areNotificationsEnabled()
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = manager(context)
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.updates_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.updates_channel_description)
                setShowBadge(false)
            },
        )
    }
}

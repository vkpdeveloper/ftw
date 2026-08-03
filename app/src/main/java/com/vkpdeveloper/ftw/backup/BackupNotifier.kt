package com.vkpdeveloper.ftw.backup

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.R

/**
 * The backup notification, in the shape people already know from WhatsApp: a
 * quiet ongoing row with a progress bar while it runs, and nothing at all when
 * it finishes.
 *
 * The progress channel is IMPORTANCE_LOW on purpose — the daily run fires at
 * 3am and must never make a sound or steal the screen. Only a failure the user
 * has to act on (Drive full, account disconnected) gets a real, dismissible
 * notification; a successful backup says nothing, because a notification you
 * always dismiss is a notification you stop reading.
 */
object BackupNotifier {

    /** Ongoing progress row. Also the foreground-service notification. */
    const val PROGRESS_NOTIFICATION_ID = 0xB4C09

    private const val FAILURE_NOTIFICATION_ID = 0xB4C0E
    private const val PROGRESS_CHANNEL_ID = "backup_progress_channel"
    private const val ALERT_CHANNEL_ID = "backup_alert_channel"

    /**
     * Progress row. [percent] < 0 renders an indeterminate bar, for the phases
     * before an upload has a byte count to report.
     */
    fun progressNotification(context: Context, text: String, percent: Int): Notification {
        ensureChannels(context)
        return NotificationCompat.Builder(context, PROGRESS_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(context.getString(R.string.backup_progress_title))
            .setContentText(text)
            .setProgress(100, percent.coerceIn(0, 100), percent < 0)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openApp(context))
            .build()
    }

    fun showProgress(context: Context, text: String, percent: Int) {
        if (!canPost(context)) return
        manager(context).notify(PROGRESS_NOTIFICATION_ID, progressNotification(context, text, percent))
    }

    fun clearProgress(context: Context) {
        manager(context).cancel(PROGRESS_NOTIFICATION_ID)
    }

    /**
     * Only for failures the user can actually do something about. A transient
     * network drop stays silent — WorkManager will retry it without anyone
     * needing to know it happened.
     */
    fun showFailure(context: Context, message: String) {
        if (!canPost(context)) return
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(context.getString(R.string.backup_failed_title))
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()
        manager(context).notify(FAILURE_NOTIFICATION_ID, notification)
    }

    /** Drop a stale failure row once a later backup succeeds. */
    fun clearFailure(context: Context) {
        manager(context).cancel(FAILURE_NOTIFICATION_ID)
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun manager(context: Context): NotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = manager(context)
        if (nm.getNotificationChannel(PROGRESS_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    PROGRESS_CHANNEL_ID,
                    context.getString(R.string.backup_progress_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = context.getString(R.string.backup_progress_channel_description)
                    setShowBadge(false)
                },
            )
        }
        if (nm.getNotificationChannel(ALERT_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    ALERT_CHANNEL_ID,
                    context.getString(R.string.backup_alert_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = context.getString(R.string.backup_alert_channel_description)
                },
            )
        }
    }
}

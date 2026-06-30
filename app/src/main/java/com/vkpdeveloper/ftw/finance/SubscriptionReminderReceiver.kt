package com.vkpdeveloper.ftw.finance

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
import java.util.Calendar

class SubscriptionReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        checkAndNotify(app)
        SubscriptionReminderScheduler.schedule(app)
    }

    private fun checkAndNotify(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val today = Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
        val subs = SubscriptionStore.read(context)
        val due = subs.filter { !it.deleted && it.debitDay == today }
        if (due.isEmpty()) return

        val sym = CurrencyController.symbolFor(com.vkpdeveloper.ftw.data.Prefs(context))

        due.forEach { sub ->
            SubscriptionStore.recordDebit(context, sub.id)
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Subscription reminders", NotificationManager.IMPORTANCE_HIGH)
                )
            }
        }

        val tapIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        due.forEach { sub ->
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("${sub.name} due today")
                .setContentText("$sym${sub.amount.toLong()} will be debited. If cancelled, decrease manually.")
                .setStyle(NotificationCompat.BigTextStyle().bigText("$sym${sub.amount.toLong()} will be debited for ${sub.name}. If you've cancelled this subscription, remove it manually from Finances → Your Subscriptions."))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(tapIntent)
                .build()
            nm.notify(NOTIFICATION_ID_BASE + sub.id.toInt(), notification)
        }
    }

    companion object {
        const val CHANNEL_ID = "subscription_reminder_channel"
        private const val NOTIFICATION_ID_BASE = 0x5B500
    }
}

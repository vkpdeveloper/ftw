package com.vkpdeveloper.ftw.finance

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.vkpdeveloper.ftw.notifications.NotifiedApps
import com.vkpdeveloper.ftw.offers.OfferFilter

/**
 * The app's only notification listener, so the one notification-access grant
 * covers both spend detection and the home screen's Notifications view
 * ([NotifiedApps]). Renaming this class would silently revoke that grant.
 */
class MoneyLogNotificationListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        NotifiedApps.onConnected(runCatching { activeNotifications }.getOrNull(), packageName)
    }

    override fun onListenerDisconnected() {
        NotifiedApps.onDisconnected()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val notification = sbn ?: return
        NotifiedApps.onRemoved(notification, runCatching { activeNotifications }.getOrNull(), packageName)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn ?: return
        NotifiedApps.onPosted(notification, packageName)
        OfferFilter.onPosted(this, notification)
        if (notification.packageName != GMAIL_PACKAGE) return
        if (notification.isOngoing) return

        val text = notification.fullText()
        if (text.isBlank()) return
        if (!text.contains("axis", ignoreCase = true) && !text.contains("amount debited", ignoreCase = true)) return

        val transaction = SmsTransactionParser.parseGmailNotification(
            message = text,
            receivedAt = notification.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        ) ?: return

        MoneyLogRepository(applicationContext).addPending(transaction)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)) {
            startService(Intent(applicationContext, MoneyLogOverlayService::class.java))
        }
    }

    private fun StatusBarNotification.fullText(): String {
        val extras = notification.extras
        return listOfNotNull(
            extras.getCharSequence("android.title")?.toString(),
            extras.getCharSequence("android.text")?.toString(),
            extras.getCharSequence("android.bigText")?.toString(),
            extras.getCharSequence("android.subText")?.toString(),
            notification.tickerText?.toString()
        ).joinToString("\n")
    }

    companion object {
        private const val GMAIL_PACKAGE = "com.google.android.gm"
    }
}

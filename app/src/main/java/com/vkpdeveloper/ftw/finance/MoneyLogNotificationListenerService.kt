package com.vkpdeveloper.ftw.finance

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.vkpdeveloper.ftw.homeline.LiveNotes
import com.vkpdeveloper.ftw.notifications.DndHider
import com.vkpdeveloper.ftw.notifications.LetThrough
import com.vkpdeveloper.ftw.notifications.NotificationBatches
import com.vkpdeveloper.ftw.notifications.NotifiedApps
import com.vkpdeveloper.ftw.notifications.history.NotificationHistory
import com.vkpdeveloper.ftw.offers.OfferFilter
import com.vkpdeveloper.ftw.otp.OtpOnHome

/**
 * The app's only notification listener, so the one notification-access grant
 * covers spend detection, the home screen's Notifications view
 * ([NotifiedApps]), hiding notifications during Do Not Disturb
 * ([DndHider]), codes the SMS app shows ([OtpOnHome]) and the notification
 * history AI reads ([NotificationHistory]). Renaming this
 * class would silently revoke that grant.
 */
class MoneyLogNotificationListenerService : NotificationListenerService() {
    private val dndHider = DndHider(this)

    override fun onListenerConnected() {
        NotifiedApps.onConnected(runCatching { activeNotifications }.getOrNull(), packageName)
        LiveNotes.onConnected(runCatching { activeNotifications }.getOrNull())
        dndHider.onConnected()
        NotificationHistory.onConnected(this, runCatching { activeNotifications }.getOrNull())
    }

    override fun onListenerDisconnected() {
        NotifiedApps.onDisconnected()
        dndHider.onDisconnected()
        NotificationHistory.onDisconnected()
    }

    override fun onInterruptionFilterChanged(interruptionFilter: Int) {
        dndHider.onInterruptionFilterChanged()
    }

    override fun onNotificationRankingUpdate(rankingMap: RankingMap?) {
        dndHider.onRankingChanged()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val notification = sbn ?: return
        NotifiedApps.onRemoved(notification, runCatching { activeNotifications }.getOrNull(), packageName)
        LiveNotes.onRemoved(notification)
        NotificationHistory.onRemoved(notification)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn ?: return
        NotifiedApps.onPosted(notification, packageName)
        LiveNotes.onPosted(notification)
        val returning = dndHider.onPosted(notification)
        // Read codes even on the way back from a Do Not Disturb hide: the SMS app
        // may have added one while it was hidden. A code read before is ignored.
        OtpOnHome.onNotification(this, notification)
        NotificationHistory.onPosted(this, notification)
        // The rest read it when it first arrived.
        if (returning) return
        LetThrough.onPosted(this, notification)
        NotificationBatches.onPosted(this, notification)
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

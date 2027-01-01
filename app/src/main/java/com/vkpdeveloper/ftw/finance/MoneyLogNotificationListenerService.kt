package com.vkpdeveloper.ftw.finance

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.vkpdeveloper.ftw.homeline.LiveLines
import com.vkpdeveloper.ftw.notifications.NotificationHider
import com.vkpdeveloper.ftw.notifications.NotifiedApps
import com.vkpdeveloper.ftw.offers.OfferFilter
import com.vkpdeveloper.ftw.otp.OtpOnHome

/**
 * The app's only notification listener, so the one notification-access grant
 * covers spend detection, the home screen's Notifications view
 * ([NotifiedApps]), hiding notifications during Do Not Disturb or until
 * the shade opens ([NotificationHider]), codes the SMS app shows ([OtpOnHome]) and home's line for
 * live notifications ([LiveLines]). Renaming this
 * class would silently revoke that grant.
 */
class MoneyLogNotificationListenerService : NotificationListenerService() {
    private val hider = NotificationHider(this)

    override fun onListenerConnected() {
        val active = runCatching { activeNotifications }.getOrNull()
        NotifiedApps.onConnected(active, packageName)
        NotifiedApps.canceller = { keys -> cancelNotifications(keys) }
        LiveLines.onConnected(this, active, packageName)
        hider.onConnected()
        com.vkpdeveloper.ftw.link.LinkNotifications.onConnected(this)
    }

    override fun onListenerDisconnected() {
        NotifiedApps.onDisconnected()
        LiveLines.onDisconnected()
        hider.onDisconnected()
        com.vkpdeveloper.ftw.link.MirrorStatusBar.notificationsChanged()
    }

    override fun onInterruptionFilterChanged(interruptionFilter: Int) {
        hider.onInterruptionFilterChanged()
    }

    override fun onNotificationRankingUpdate(rankingMap: RankingMap?) {
        hider.onRankingChanged()
        // An app just made silent leaves the status bar.
        com.vkpdeveloper.ftw.link.MirrorStatusBar.notificationsChanged()
    }

    /** Android 8+ calls only this one, with why it went; computers need to know a snooze from a dismissal. */
    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) {
        removed(sbn ?: return, reason)
    }

    /** Before Android 8 removals come without a reason. */
    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        removed(sbn ?: return, 0)
    }

    private fun removed(notification: StatusBarNotification, reason: Int) {
        NotifiedApps.onRemoved(notification)
        LiveLines.onRemoved(notification)
        com.vkpdeveloper.ftw.link.LinkNotifications.onRemoved(this, notification, reason)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn ?: return
        NotifiedApps.onPosted(notification, packageName)
        LiveLines.onPosted(this, notification, packageName)
        val returning = hider.onPosted(notification)
        // Read codes even on the way back from a hide: the SMS app
        // may have added one while it was hidden. A code read before is ignored.
        OtpOnHome.onNotification(this, notification)
        // Computers get what is still in the shade a moment later, after Offers and hiding had their say.
        com.vkpdeveloper.ftw.link.LinkNotifications.onPosted(this, notification)
        // The rest read it when it first arrived.
        if (returning) return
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

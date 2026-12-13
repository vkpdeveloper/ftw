package com.vkpdeveloper.ftw.offers

import android.app.ActivityOptions
import android.app.Notification
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.telecom.TelecomManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.vkpdeveloper.ftw.data.Prefs
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * Settings > Notifications > Quiet promotions. Called by the app's notification listener for every new
 * notification; when the switch is on, ads from the apps
 * [OfferClassifier.appEligible] covers leave the shade and are listed on the
 * Offers page instead. Nothing is sent
 * anywhere and notification text is never logged.
 */
object OfferFilter {

    private var listener = WeakReference<NotificationListenerService>(null)
    /** Package name to its system flags, read once per process. */
    private val appFlags = ConcurrentHashMap<String, AppKind>()
    private val labels = ConcurrentHashMap<String, String>()

    fun onPosted(service: NotificationListenerService, sbn: StatusBarNotification) {
        val prefs = Prefs(service)
        if (!prefs.offersFilterEnabled) return
        listener = WeakReference(service)
        val notification = sbn.notification ?: return
        if (!sbn.mayHold() || !appEligible(service, sbn.packageName)) return
        if (!OfferClassifier.eligible(notification.category, notification.isFromPerson())) return

        val extras = notification.extras
        val notice = OfferNotice(
            pkg = sbn.packageName,
            channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) notification.channelId else null,
            category = notification.category,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim(),
            text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
                ?.toString().orEmpty().trim(),
        )
        if (notice.title.isEmpty() && notice.text.isEmpty()) return

        val hold = OfferClassifier.shouldHold(notice, OfferCorrections.load(prefs))
        val entry = OfferEntry(
            key = sbn.key,
            appLabel = label(service, sbn.packageName),
            notice = notice,
            held = hold,
            postTime = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis(),
        )
        OffersToday.record(service, entry, notification.contentIntent)
        if (hold) runCatching { service.cancelNotification(sbn.key) }
    }

    /**
     * Flips a Today row and remembers it for next time. Holding a row that
     * is still in the shade removes it there too.
     */
    fun correct(context: Context, entry: OfferEntry) {
        val hold = !entry.held
        OfferCorrections.add(Prefs(context), OfferClassifier.correctionFor(entry.notice, hold))
        OffersToday.setHeld(context, entry.key, hold)
        if (hold) {
            listener.get()?.let { runCatching { it.cancelNotification(entry.key) } }
            // One FTW hides on the phone may still show on computers (Show during Do Not Disturb).
            com.vkpdeveloper.ftw.link.LinkNotifications.onCancelledWhileHidden(entry.key)
        }
    }

    /** Opens the notification's own target, if FTW still has it. */
    fun open(entry: OfferEntry): Boolean {
        val intent = OffersToday.intent(entry.key) ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // FTW is in front when the row is tapped; let the app's
                // activity start on that.
                val options = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                )
                intent.send(null, 0, null, null, null, null, options.toBundle())
            } else {
                intent.send()
            }
        }.isSuccess
    }

    // Ongoing, foreground-service, full-screen and group-summary
    // notifications are left alone.
    private fun StatusBarNotification.mayHold(): Boolean {
        val n = notification
        return isClearable &&
            !isOngoing &&
            n.flags and Notification.FLAG_FOREGROUND_SERVICE == 0 &&
            n.flags and Notification.FLAG_GROUP_SUMMARY == 0 &&
            n.fullScreenIntent == null
    }

    /** Chats and anything naming a person (calls, messages) are never held. */
    private fun Notification.isFromPerson(): Boolean {
        val template = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        return template.contains("MessagingStyle") ||
            template.contains("CallStyle") ||
            extras.containsKey(Notification.EXTRA_MESSAGES) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                !extras.getParcelableArrayList<android.os.Parcelable>(Notification.EXTRA_PEOPLE_LIST).isNullOrEmpty())
    }

    private fun appEligible(context: Context, pkg: String): Boolean {
        val kind = appFlags.getOrPut(pkg) {
            val info = runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
            when {
                info == null -> AppKind.UNKNOWN
                info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0 -> AppKind.UPDATED_SYSTEM
                info.flags and ApplicationInfo.FLAG_SYSTEM != 0 -> AppKind.SYSTEM
                else -> AppKind.USER
            }
        }
        if (kind != AppKind.USER && kind != AppKind.UPDATED_SYSTEM) return false
        // Read each time (the SMS app within a minute): the user can change their phone or SMS app.
        val never = setOfNotNull(
            context.packageName,
            runCatching { context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage }.getOrNull(),
            com.vkpdeveloper.ftw.otp.DefaultSmsApp.get(context),
        )
        return OfferClassifier.appEligible(pkg, kind, never)
    }

    private fun label(context: Context, pkg: String): String = labels.getOrPut(pkg) {
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }
}

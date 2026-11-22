package com.vkpdeveloper.ftw.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.ContactsContract
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import androidx.core.os.BundleCompat
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.otp.DefaultSmsApp
import com.vkpdeveloper.ftw.otp.OtpOnHome

/**
 * "Hide notifications during Do Not Disturb", for phones whose DND silences
 * notifications but still shows them in the shade. Lives inside the app's
 * one notification listener and runs on its main thread.
 *
 * Hiding is a snooze, never a dismissal: Android keeps the notification and
 * posts it again by itself, so nothing is lost if FTW stops or the phone
 * restarts. Each snooze lasts until the next [DndHiding.HIDE_CHUNK_MS] mark;
 * one that comes back while DND is still on is hidden again.
 *
 * When DND ends or the setting goes off, every hidden one is re-snoozed for
 * [RETURN_IN_MS], which brings it back right away. A notification back from a
 * snooze sounds like a new one, so notification sounds are muted for
 * [QUIET_FOR_MS] while they return. Android drops that mute itself if the
 * listener goes away.
 *
 * The SMS app's notifications with a code always stay. Android keeps an app's
 * updates to a snoozed notification to itself, so a code that lands in a
 * hidden conversation would never reach FTW. While the screen is on, the
 * hidden ones are looked at every [CODE_CHECK_MS] and any that now show a
 * code come back.
 */
class DndHider(private val service: NotificationListenerService) {

    private val prefs: SharedPreferences by lazy { service.getSharedPreferences(PREFS_FILE, 0) }

    /** Notification key → when it was last hidden. On disk so a restart can still bring them back. */
    private val hidden: SharedPreferences by lazy { service.getSharedPreferences(HIDDEN_FILE, 0) }

    private val handler = Handler(Looper.getMainLooper())
    private val unmute = Runnable { runCatching { service.requestListenerHints(0) } }
    private val recheck = Runnable {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && shouldHide()) hide()
    }

    private val checkCodes = Runnable {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) bringBackCodes()
    }

    /**
     * Posts and ranking updates come in bursts (a post, then its ranking, then
     * the ranking after a snooze), and each full pass asks the system for the
     * whole shade, so they share one pass every [PASS_DELAY_MS].
     */
    private val pass = Runnable {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runPass()
    }

    /** Hidden notifications that came back since the last pass, decided by the next one. */
    private val returning = mutableSetOf<String>()

    private var lastPruneAt = 0L

    private val settingListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.HIDE_NOTIFICATIONS_DURING_DND && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) refresh()
    }

    fun onConnected() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        prefs.registerOnSharedPreferenceChangeListener(settingListener)
        refresh()
    }

    fun onDisconnected() {
        prefs.unregisterOnSharedPreferenceChangeListener(settingListener)
        handler.removeCallbacks(unmute)
        handler.removeCallbacks(recheck)
        handler.removeCallbacks(checkCodes)
        handler.removeCallbacks(pass)
        returning.clear()
    }

    fun onInterruptionFilterChanged() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        refresh()
    }

    /** Turning DND on reaches the rankings a moment after the filter, so look again here. */
    fun onRankingChanged() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (shouldHide()) schedulePass()
    }

    /**
     * Returns true when [sbn] is one FTW hid, coming back. The caller already
     * handled it the first time it was posted.
     */
    fun onPosted(sbn: StatusBarNotification): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val isReturning = hidden.contains(sbn.key)
        if (!shouldHide()) {
            if (isReturning) hidden.edit { remove(sbn.key) }
            return isReturning
        }
        if (isReturning) returning += sbn.key
        schedulePass()
        return isReturning
    }

    private fun schedulePass() {
        if (!handler.hasCallbacks(pass)) handler.postDelayed(pass, PASS_DELAY_MS)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun runPass() {
        val back = returning.toList()
        returning.clear()
        val showing = if (shouldHide()) hide() else null
        // Forget one only once it is back to stay. Android can post the same
        // notification twice in a row (when it groups an app's notifications),
        // and by the second time it may already be hidden again.
        val stays = back.filter { showing == null || it in showing }
        if (stays.isNotEmpty()) hidden.edit { stays.forEach { remove(it) } }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun refresh() {
        if (!shouldHide()) {
            restore()
            return
        }
        hide()
        // Some may be hidden from before a restart.
        watchForCodes()
    }

    private fun shouldHide(): Boolean =
        prefs.getBoolean(Prefs.HIDE_NOTIFICATIONS_DURING_DND, false) &&
            DndHiding.dndOn(service.currentInterruptionFilter)

    /** Snoozes what DND would silence and returns the keys left showing. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun hide(): Set<String> {
        val rankings = service.currentRanking ?: return emptySet()
        val active = runCatching { service.activeNotifications }.getOrNull() ?: return emptySet()
        val now = System.currentTimeMillis()
        val smsApp = DefaultSmsApp.get(service)
        val shown = active.map { it.toShown(rankings, smsApp) }
        val decision = DndHiding.decide(
            service.currentInterruptionFilter,
            senderRules(),
            shown,
            service.packageName,
            now,
            ::senderOf,
        )
        handler.removeCallbacks(recheck)
        decision.recheckAt?.let { handler.postDelayed(recheck, it - now + RECHECK_SLACK_MS) }
        val keys = decision.hide
        if (keys.isNotEmpty()) {
            val hideFor = DndHiding.hideFor(now)
            hidden.edit {
                // Stale keys only need to go now and then, not on every pass.
                if (now - lastPruneAt > PRUNE_EVERY_MS) {
                    prune(now)
                    lastPruneAt = now
                }
                for (key in keys) {
                    // The snooze lands a moment later, and a post and a ranking
                    // update often arrive together: ask once.
                    if (now - hidden.getLong(key, 0L) < ASKED_RECENTLY_MS) continue
                    if (runCatching { service.snoozeNotification(key, hideFor) }.isSuccess) putLong(key, now)
                }
            }
            if (shown.any { it.packageName == smsApp && it.key in keys }) watchForCodes()
        }
        return active.map { it.key }.toSet() - keys.toSet()
    }

    private fun watchForCodes() {
        if (!handler.hasCallbacks(checkCodes)) handler.postDelayed(checkCodes, CODE_CHECK_MS)
    }

    /**
     * Brings back the SMS app's hidden notifications that now show a code. They
     * then stay, since codes are never hidden. Stops once none are hidden, and
     * skips a look while the screen is off: the code would wait for the screen
     * anyway, and the wake-ups stop with the phone asleep.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun bringBackCodes() {
        if (!shouldHide()) return
        if (service.getSystemService(PowerManager::class.java).isInteractive) {
            val smsApp = DefaultSmsApp.get(service) ?: return
            val snoozed = runCatching { service.snoozedNotifications }.getOrNull() ?: return
            val hiddenSms = snoozed.filter { it.packageName == smsApp && hidden.contains(it.key) }
            if (hiddenSms.isEmpty()) return
            for (sbn in hiddenSms) {
                if (OtpOnHome.codeIn(sbn.notification) != null) runCatching { service.snoozeNotification(sbn.key, RETURN_IN_MS) }
            }
        }
        handler.postDelayed(checkCodes, CODE_CHECK_MS)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun restore() {
        hidden.edit { prune(System.currentTimeMillis()) }
        val keys = hidden.all.keys
        if (keys.isEmpty()) return
        runCatching { service.requestListenerHints(NotificationListenerService.HINT_HOST_DISABLE_NOTIFICATION_EFFECTS) }
        for (key in keys) runCatching { service.snoozeNotification(key, RETURN_IN_MS) }
        handler.removeCallbacks(unmute)
        handler.postDelayed(unmute, QUIET_FOR_MS)
    }

    /**
     * Forgets keys hidden long enough ago that their snooze has ended. Those
     * came back or were cleared by their app while hidden.
     */
    private fun SharedPreferences.Editor.prune(now: Long) {
        hidden.all.forEach { (key, at) ->
            if (at !is Long || now - at > DndHiding.HIDE_CHUNK_MS + DndHiding.MIN_HIDE_MS + ASKED_RECENTLY_MS) remove(key)
        }
    }

    private fun StatusBarNotification.toShown(rankings: NotificationListenerService.RankingMap, smsApp: String?): DndHiding.Shown {
        val ranking = NotificationListenerService.Ranking()
        val ranked = rankings.getRanking(key, ranking)
        val flags = notification.flags
        return DndHiding.Shown(
            key = key,
            packageName = packageName,
            groupKey = if (isGroup) groupKey else null,
            isSummary = flags and Notification.FLAG_GROUP_SUMMARY != 0,
            isAutoSummary = flags and FLAG_AUTOGROUP_SUMMARY != 0,
            sticky = !isClearable ||
                flags and Notification.FLAG_FOREGROUND_SERVICE != 0 ||
                notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION),
            // Without a ranking there is no telling what DND thinks of it: leave it be.
            allowedByDnd = !ranked || ranking.matchesInterruptionFilter(),
            hiddenByAndroid = ranked && ranking.suppressedVisualEffects and HIDDEN_BY_ANDROID == HIDDEN_BY_ANDROID,
            showsCode = packageName == smsApp && OtpOnHome.codeIn(notification) != null,
            people = notification.people(),
            postedAt = postTime,
            wasHidden = hidden.contains(key),
        )
    }

    /** The DND that applies right now, merged across every mode that is on. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun senderRules(): DndHiding.SenderRules? {
        val policy = runCatching {
            service.getSystemService(NotificationManager::class.java).consolidatedNotificationPolicy
        }.getOrNull() ?: return null
        fun from(category: Int, senders: Int) = senders.takeIf { policy.priorityCategories and category != 0 }
        return DndHiding.SenderRules(
            callsFrom = from(NotificationManager.Policy.PRIORITY_CATEGORY_CALLS, policy.priorityCallSenders),
            messagesFrom = from(NotificationManager.Policy.PRIORITY_CATEGORY_MESSAGES, policy.priorityMessageSenders),
        )
    }

    /**
     * FTW's own run of the contact check Android makes after posting, using
     * the same lookups, so a sender DND won't let through can be hidden
     * straight away. Null when FTW can't read contacts.
     */
    private fun senderOf(people: List<String>): DndHiding.Sender? {
        if (service.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        var sender = DndHiding.Sender.STRANGER
        for (handle in people.take(MAX_PEOPLE)) {
            val uri = Uri.parse(handle)
            val lookup = when {
                uri.scheme == "tel" ->
                    Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(uri.schemeSpecificPart))
                uri.scheme == "mailto" ->
                    Uri.withAppendedPath(ContactsContract.CommonDataKinds.Email.CONTENT_LOOKUP_URI, Uri.encode(uri.schemeSpecificPart))
                handle.startsWith(ContactsContract.Contacts.CONTENT_LOOKUP_URI.toString()) -> uri
                // Android can't place `name:` people either.
                else -> continue
            }
            val rows = runCatching {
                service.contentResolver.query(lookup, arrayOf(ContactsContract.Contacts.STARRED), null, null, null)
            }.getOrElse { return null } ?: continue
            rows.use {
                while (it.moveToNext()) {
                    if (it.getInt(0) != 0) return DndHiding.Sender.STARRED
                    sender = DndHiding.Sender.CONTACT
                }
            }
        }
        return sender
    }

    /** The people on a notification, read the way Android reads them for its contact check. */
    private fun Notification.people(): List<String> {
        val list = BundleCompat.getParcelableArrayList(extras, Notification.EXTRA_PEOPLE_LIST, Person::class.java)
            .orEmpty()
            .map { it.uri ?: it.name?.let { name -> "name:$name" }.orEmpty() }
        @Suppress("DEPRECATION")
        val legacy = extras.getStringArray(Notification.EXTRA_PEOPLE).orEmpty().toList()
        return (legacy + list).filter { it.isNotEmpty() }.distinct()
    }

    private companion object {
        const val PREFS_FILE = "com.vkpdeveloper.ftw"
        const val HIDDEN_FILE = "dnd_hidden_notifications"
        const val RETURN_IN_MS = 500L
        const val QUIET_FOR_MS = 3_000L
        const val ASKED_RECENTLY_MS = 2_000L
        const val RECHECK_SLACK_MS = 100L
        const val CODE_CHECK_MS = 5_000L
        const val PASS_DELAY_MS = 200L
        const val PRUNE_EVERY_MS = 60_000L

        /** Android looks at no more than this many people per notification. */
        const val MAX_PEOPLE = 10

        const val HIDDEN_BY_ANDROID =
            NotificationManager.Policy.SUPPRESSED_EFFECT_STATUS_BAR or NotificationManager.Policy.SUPPRESSED_EFFECT_NOTIFICATION_LIST

        /** Notification.FLAG_AUTOGROUP_SUMMARY, hidden from the SDK. */
        const val FLAG_AUTOGROUP_SUMMARY = 0x400
    }
}

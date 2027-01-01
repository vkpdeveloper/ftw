package com.vkpdeveloper.ftw.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.os.BundleCompat
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.otp.DefaultSmsApp
import com.vkpdeveloper.ftw.otp.OtpOnHome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Hides notifications for two settings: "Hide notifications during Do Not
 * Disturb", for phones whose DND silences notifications but still shows them
 * in the shade, and "Show notifications only in the shade", which keeps them
 * out of the status bar and lock screen until the shade is pulled down
 * ([NotificationShade]). Lives inside the app's one notification listener and
 * runs on its main thread.
 *
 * Hiding is a snooze, never a dismissal: Android keeps the notification and
 * posts it again by itself, so nothing is lost if FTW stops or the phone
 * restarts. A DND hide lasts until the next [DndHiding.HIDE_CHUNK_MS] mark and
 * a shade hide for [ShadeHiding.HIDE_MS]; one that comes back while still
 * hidden for a reason is hidden again.
 *
 * When a reason ends (DND ends, the shade opens, a setting goes off), every
 * hidden one is re-snoozed for [RETURN_IN_MS], which brings it back right
 * away, and whatever the other reason still hides is hidden again. A
 * notification back from a snooze sounds like a new one, so notification
 * sounds are muted for [QUIET_FOR_MS] while they return. Android drops that
 * mute itself if the listener goes away.
 *
 * The SMS app's notifications with a code always stay. Android keeps an app's
 * updates to a snoozed notification to itself, so a code that lands in a
 * hidden conversation would never reach FTW. While the screen is on, the
 * hidden ones are looked at every [CODE_CHECK_MS], and soon after a change to
 * the phone's texts where FTW may read those. Any that now show a code come
 * back.
 */
class NotificationHider(private val service: NotificationListenerService) {

    private val prefs: SharedPreferences by lazy { service.getSharedPreferences(PREFS_FILE, 0) }

    /** Notification key → when its snooze ends. On disk so a restart can still bring them back. */
    private val hidden: SharedPreferences by lazy { service.getSharedPreferences(HIDDEN_FILE, 0) }

    /** Notification key → when FTW last asked to snooze it. */
    private val askedAt = HashMap<String, Long>()

    /** What [senderOf] last found for a notification's people, and when. */
    private val senders = HashMap<List<String>, Pair<DndHiding.Sender, Long>>()

    /** The reasons in force at the last [refresh], to tell when one ended. */
    private var hidingFor = Reasons(dnd = false, shade = false)

    private val handler = Handler(Looper.getMainLooper())
    private val unmute = Runnable { runCatching { service.requestListenerHints(0) } }
    private val recheck = Runnable {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && shouldHide()) hide()
    }

    private val scope = MainScope()

    /** Whether [screenWatch] and [textWatch] are registered: only while a text may be hidden. */
    private var watching = false
    private var watchAskedAt = 0L

    /** Runs again and again while the screen is on and a text may be hidden. */
    private val checkCodes = object : Runnable {
        override fun run() {
            handler.postDelayed(this, CODE_CHECK_MS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) bringBackCodes()
        }
    }

    private val checkNewText = Runnable {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) bringBackCodes()
    }

    private val screenWatch = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            handler.removeCallbacks(checkCodes)
            handler.removeCallbacks(checkNewText)
            if (intent.action == Intent.ACTION_SCREEN_ON) handler.post(checkCodes)
        }
    }

    /** Not the only way in, since RCS messages may never reach this store. */
    private val textWatch = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            // With the screen off, the look when it turns on finds it.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !handler.hasCallbacks(checkCodes)) return
            handler.removeCallbacks(checkNewText)
            handler.postDelayed(checkNewText, TEXT_SETTLE_MS)
        }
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
        if (key in SETTINGS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) refresh()
    }

    private val shadeListener = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) refresh()
    }

    fun onConnected() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        prefs.registerOnSharedPreferenceChangeListener(settingListener)
        NotificationShade.addListener(shadeListener)
        refresh()
    }

    fun onDisconnected() {
        prefs.unregisterOnSharedPreferenceChangeListener(settingListener)
        NotificationShade.removeListener(shadeListener)
        handler.removeCallbacks(unmute)
        handler.removeCallbacks(recheck)
        scope.coroutineContext.cancelChildren()
        stopWatchingForCodes()
        handler.removeCallbacks(pass)
        returning.clear()
        askedAt.clear()
        hidingFor = Reasons(dnd = false, shade = false)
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
        // Never hidden, and a download posts several a second. One that stops
        // being ongoing is posted again, and that post gets its pass.
        if (!isReturning && (sbn.packageName == service.packageName || sbn.isSticky())) return false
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

    /**
     * Brings everything back when a reason ended, since only the reasons still
     * in force can say what stays hidden, then hides what they hide.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun refresh() {
        val now = reasons()
        val ended = (hidingFor.dnd && !now.dnd) || (hidingFor.shade && !now.shade)
        hidingFor = now
        if (ended || !now.any) restore()
        if (!now.any) return
        hide()
        // Some may be hidden from before a restart.
        watchForCodes()
    }

    private data class Reasons(val dnd: Boolean, val shade: Boolean) {
        val any get() = dnd || shade
    }

    private fun reasons() = Reasons(
        dnd = prefs.getBoolean(Prefs.HIDE_NOTIFICATIONS_DURING_DND, false) &&
            DndHiding.dndOn(service.currentInterruptionFilter),
        // Without the accessibility service nothing would ever bring them back.
        shade = prefs.getBoolean(Prefs.NOTIFICATIONS_ONLY_IN_SHADE, false) &&
            NotificationShade.watching && !NotificationShade.open,
    )

    private fun shouldHide(): Boolean = reasons().any

    /** Snoozes what the reasons in force hide and returns the keys left showing. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun hide(): Set<String> {
        val reasons = reasons()
        val rankings = service.currentRanking ?: return emptySet()
        val active = runCatching { service.activeNotifications }.getOrNull() ?: return emptySet()
        val now = System.currentTimeMillis()
        val smsApp = DefaultSmsApp.get(service)
        val shown = active.map { it.toShown(rankings, smsApp) }
        val decision = if (reasons.dnd) {
            DndHiding.decide(
                service.currentInterruptionFilter,
                senderRules(),
                shown,
                service.packageName,
                now,
                ::senderOf,
            )
        } else {
            DndHiding.Decision(emptyList(), null)
        }
        handler.removeCallbacks(recheck)
        decision.recheckAt?.let { handler.postDelayed(recheck, it - now + RECHECK_SLACK_MS) }
        val shadeKeys = if (reasons.shade) ShadeHiding.decide(shown, service.packageName).toSet() else emptySet()
        val keys = decision.hide.toSet() + shadeKeys
        if (keys.isNotEmpty()) {
            val dndFor = DndHiding.hideFor(now)
            hidden.edit {
                // Stale keys only need to go now and then, not on every pass.
                if (now - lastPruneAt > PRUNE_EVERY_MS) {
                    prune(now)
                    askedAt.values.removeAll { now - it >= ASKED_RECENTLY_MS }
                    lastPruneAt = now
                }
                for (key in keys) {
                    // The snooze lands a moment later, and a post and a ranking
                    // update often arrive together: ask once.
                    if (now - (askedAt[key] ?: 0L) < ASKED_RECENTLY_MS) continue
                    val hideFor = if (key in shadeKeys) ShadeHiding.HIDE_MS else dndFor
                    if (runCatching { service.snoozeNotification(key, hideFor) }.isSuccess) {
                        askedAt[key] = now
                        putLong(key, now + hideFor)
                    }
                }
            }
            if (shown.any { it.packageName == smsApp && it.key in keys }) watchForCodes()
        }
        return active.map { it.key }.toSet() - keys
    }

    private fun watchForCodes() {
        watchAskedAt = SystemClock.elapsedRealtime()
        if (!watching) {
            watching = true
            val screen = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
            ContextCompat.registerReceiver(service, screenWatch, screen, ContextCompat.RECEIVER_NOT_EXPORTED)
            if (service.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED) {
                runCatching { service.contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, textWatch) }
            }
        }
        if (!handler.hasCallbacks(checkCodes) && service.getSystemService(PowerManager::class.java).isInteractive) {
            handler.postDelayed(checkCodes, CODE_CHECK_MS)
        }
    }

    private fun stopWatchingForCodes() {
        handler.removeCallbacks(checkCodes)
        handler.removeCallbacks(checkNewText)
        if (!watching) return
        watching = false
        runCatching { service.unregisterReceiver(screenWatch) }
        service.contentResolver.unregisterContentObserver(textWatch)
    }

    /**
     * Brings back the SMS app's hidden notifications that now show a code. They
     * then stay, since codes are never hidden. Stops watching once none are
     * hidden.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun bringBackCodes() {
        if (!shouldHide()) {
            stopWatchingForCodes()
            return
        }
        val startedAt = SystemClock.elapsedRealtime()
        scope.launch {
            val texts = withContext(Dispatchers.IO) { hiddenTexts() }
            // One hidden during this look, or just before it, may be missing from the list.
            if (texts.isEmpty() && startedAt - watchAskedAt >= ASKED_RECENTLY_MS) stopWatchingForCodes()
            for ((key, showsCode) in texts) {
                // It may have come back to stay meanwhile, and must not blink away again.
                if (showsCode && hidden.contains(key)) runCatching { service.snoozeNotification(key, RETURN_IN_MS) }
            }
        }
    }

    /** The SMS app's hidden notifications by key, and whether each shows a code. Slow: runs off the main thread. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun hiddenTexts(): Map<String, Boolean> {
        val smsApp = DefaultSmsApp.get(service) ?: return emptyMap()
        val snoozed = runCatching { service.snoozedNotifications }.getOrNull() ?: return emptyMap()
        return snoozed
            .filter { it.packageName == smsApp && hidden.contains(it.key) }
            .associate { it.key to (OtpOnHome.codeIn(it.notification) != null) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun restore() {
        hidden.edit { prune(System.currentTimeMillis()) }
        // A quick peek at the shade must not stop them hiding again once it closes.
        askedAt.clear()
        val keys = hidden.all.keys
        if (keys.isEmpty()) return
        runCatching { service.requestListenerHints(NotificationListenerService.HINT_HOST_DISABLE_NOTIFICATION_EFFECTS) }
        for (key in keys) runCatching { service.snoozeNotification(key, RETURN_IN_MS) }
        handler.removeCallbacks(unmute)
        handler.postDelayed(unmute, QUIET_FOR_MS)
    }

    /**
     * Forgets keys whose snooze has ended. Those came back or were cleared by
     * their app while hidden.
     */
    private fun SharedPreferences.Editor.prune(now: Long) {
        hidden.all.forEach { (key, until) ->
            if (until !is Long || now > until + ASKED_RECENTLY_MS) remove(key)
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
            sticky = isSticky(),
            // Without a ranking there is no telling what DND thinks of it: leave it be.
            allowedByDnd = !ranked || ranking.matchesInterruptionFilter(),
            hiddenByAndroid = ranked && ranking.suppressedVisualEffects and HIDDEN_BY_ANDROID == HIDDEN_BY_ANDROID,
            showsCode = packageName == smsApp && OtpOnHome.codeIn(notification) != null,
            people = notification.people(),
            postedAt = postTime,
            wasHidden = hidden.contains(key),
        )
    }

    private fun StatusBarNotification.isSticky(): Boolean =
        !isClearable ||
            notification.flags and Notification.FLAG_FOREGROUND_SERVICE != 0 ||
            notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)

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
     * straight away. Null when FTW can't read contacts. An answer is kept for
     * [SENDER_KEPT_MS], since every pass asks again for the same people.
     */
    private fun senderOf(people: List<String>): DndHiding.Sender? {
        val now = System.currentTimeMillis()
        senders.values.removeAll { (_, at) -> now - at !in 0 until SENDER_KEPT_MS }
        senders[people]?.let { return it.first }
        return lookUpSender(people)?.also { senders[people] = it to now }
    }

    private fun lookUpSender(people: List<String>): DndHiding.Sender? {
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

    companion object {
        private const val PREFS_FILE = "com.vkpdeveloper.ftw"
        /** Named for the first setting that used it; the shade's hides live here too. */
        private const val HIDDEN_FILE = "dnd_hidden_notifications"

        private val SETTINGS = setOf(Prefs.HIDE_NOTIFICATIONS_DURING_DND, Prefs.NOTIFICATIONS_ONLY_IN_SHADE)
        private const val RETURN_IN_MS = 500L
        private const val QUIET_FOR_MS = 3_000L
        private const val ASKED_RECENTLY_MS = 2_000L
        private const val RECHECK_SLACK_MS = 100L
        private const val CODE_CHECK_MS = 5_000L

        /** The SMS app saves a text first and updates its notification a moment later. */
        private const val TEXT_SETTLE_MS = 1_000L
        private const val PASS_DELAY_MS = 200L
        private const val PRUNE_EVERY_MS = 60_000L

        /** Android looks at no more than this many people per notification. */
        private const val MAX_PEOPLE = 10

        private const val SENDER_KEPT_MS = 60_000L

        private const val HIDDEN_BY_ANDROID =
            NotificationManager.Policy.SUPPRESSED_EFFECT_STATUS_BAR or NotificationManager.Policy.SUPPRESSED_EFFECT_NOTIFICATION_LIST

        /** Notification.FLAG_AUTOGROUP_SUMMARY, hidden from the SDK. */
        private const val FLAG_AUTOGROUP_SUMMARY = 0x400

        /**
         * Whether FTW snoozed the notification with [key] and it has not come
         * back to stay yet. The key is written before the snooze lands, so it
         * already reads true when Android reports the removal.
         */
        fun isHidden(context: Context, key: String): Boolean =
            context.getSharedPreferences(HIDDEN_FILE, 0).contains(key)
    }
}

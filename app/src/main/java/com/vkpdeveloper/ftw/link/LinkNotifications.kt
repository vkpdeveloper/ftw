package com.vkpdeveloper.ftw.link

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.homeline.LiveLines
import com.vkpdeveloper.ftw.notifications.NotificationHider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * `notifications`: mirrors the shade to computers through the app's one
 * notification listener.
 *
 * A computer only sees what the phone itself still shows. The Offers filter
 * cancels held ads and Do Not Disturb hiding snoozes notifications as they
 * arrive, so each one is forwarded a moment later and only if it is still in
 * the shade. Deep mode's blocked apps stay back while a session runs, and
 * apps turned off in Settings > Computers > Notifications always do.
 * Ongoing, live and media notifications never go this way (live ones have
 * [LinkLive], media has `media.*`).
 *
 * The one exception is Show during Do Not Disturb ([LinkDnd]): while it
 * applies, what FTW hides on the phone still goes to computers, and stays
 * there while it is hidden.
 */
object LinkNotifications {
    private const val TAG = "LinkNotifications"
    private const val SETTLE_MS = 400L
    /** A notification that keeps updating still goes out at least this often. */
    private const val SETTLE_MAX_MS = 1_000L

    private val handler = Handler(Looper.getMainLooper())
    /** Posts waiting to settle, by key; only touched on the main thread, where the listener's callbacks run. */
    private val settling = HashMap<String, Settling>()
    private class Settling(val first: Long, val task: Runnable)
    /** Builds and sends posts one at a time, in the order they settled, off the main thread. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val serial: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
    /**
     * Keys being sent right now, with what happened to each meanwhile, so a
     * post built just before its removal never reaches computers after it.
     */
    private val flying = HashMap<String, Int>()
    private const val FLYING = 0
    private const val REMOVED = 1
    private const val SNOOZED = 2
    private var listener = WeakReference<NotificationListenerService>(null)
    /** Keys sent to computers with their app, so removals are only sent for those. */
    private val forwarded = ConcurrentHashMap<String, String>()
    /**
     * Keys FTW hid on the phone that computers still show, for Show during
     * Do Not Disturb. Only an end that is not FTW's own snooze takes them off.
     */
    private val shownWhileHidden: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val labels = ConcurrentHashMap<String, String>()
    /**
     * The latest post Android reported for each key: a number that only goes
     * up, and the post's own time. Mark as read after a reply uses it to see
     * whether a notification was updated since, which `Notification.when`
     * alone can't show.
     */
    private val posts = ConcurrentHashMap<String, Post>()
    private val postCount = AtomicLong()
    private class Post(val seq: Long, val postTime: Long)

    /** The listener while notification access is on, for [AgentTimers]; null when it is off. */
    internal fun listenerService(): NotificationListenerService? = listener.get()

    fun onConnected(service: NotificationListenerService) {
        listener = WeakReference(service)
        MirrorStatusBar.notificationsChanged()
        LinkNotifHistory.onConnected(service)
    }

    fun onPosted(service: NotificationListenerService, sbn: StatusBarNotification) {
        listener = WeakReference(service)
        posts[sbn.key] = Post(postCount.incrementAndGet(), sbn.postTime)
        LinkCalls.onNotification(service, sbn)
        MirrorStatusBar.notificationsChanged()
        // Read now, whole: a moment later the app may have deleted it.
        LinkNotifHistory.onPosted(service, sbn)
        if (!Link.hasReady || !LinkFeatures.notifications(service)) return
        if (!forwardable(service, sbn)) return
        val key = sbn.key
        val now = SystemClock.uptimeMillis()
        // Re-posts of one key in quick succession go out once, as the shade shows it then.
        val first = settling.remove(key)?.let { handler.removeCallbacks(it.task); it.first } ?: now
        val task = Runnable {
            settling.remove(key)
            Link.scope.launch(serial) { forward(service, key, sbn) }
        }
        settling[key] = Settling(first, task)
        handler.postAtTime(task, settleAt(first, now, SETTLE_MS, SETTLE_MAX_MS))
    }

    private fun forward(service: NotificationListenerService, key: String, latest: StatusBarNotification) {
        synchronized(flying) { flying[key] = FLYING }
        val showing = showing(service, key)
        // A hidden one goes only while Show during Do Not Disturb still applies, so a key
        // left over from before (its app cleared it while snoozed) never sends one now.
        val live = showing ?: latest.takeIf { key in shownWhileHidden && LinkDnd.showsThrough(service) }
        val json = live?.let {
            runCatching { toJson(service, it).put("t", "notif.posted") }
                .onFailure { e -> Log.w(TAG, "Could not forward ${it.packageName}", e) }
                .getOrNull()
        }
        synchronized(flying) {
            val since = flying.remove(key)
            if (since == REMOVED) return
            // Hidden since it was looked up: it stays on computers as hidden.
            if (showing != null && since != SNOOZED) shownWhileHidden -= key
            if (live == null || json == null) return
            forwarded[key] = live.packageName
            Link.broadcast(json)
        }
    }

    /** Tells computers [key] is gone if they were sent it, and stops one being sent right now. */
    private fun retract(key: String) {
        synchronized(flying) {
            if (key in flying) flying[key] = REMOVED
            if (forwarded.remove(key) != null) Link.broadcast(JSONObject().put("t", "notif.removed").put("key", key))
        }
    }

    /**
     * [reason] is the listener's `REASON_*`, or 0 before Android 8, which
     * gives none. A snooze FTW made for Do Not Disturb hiding leaves the
     * notification on computers while Show during Do Not Disturb applies.
     */
    fun onRemoved(context: Context, sbn: StatusBarNotification, reason: Int = 0) {
        LinkCalls.onNotificationRemoved(sbn)
        MirrorStatusBar.notificationsChanged()
        val key = sbn.key
        if (reason != NotificationListenerService.REASON_SNOOZED) posts.remove(key)
        if (reason == NotificationListenerService.REASON_SNOOZED && keepsWhileHidden(context, sbn)) {
            synchronized(flying) {
                if (key in flying) flying[key] = SNOOZED
                shownWhileHidden += key
            }
            return
        }
        shownWhileHidden -= key
        retract(key)
    }

    private fun keepsWhileHidden(context: Context, sbn: StatusBarNotification): Boolean {
        if (!NotificationHider.isHidden(context, sbn.key)) return false
        // When Do Not Disturb ends, FTW brings hidden ones back with one more
        // short snooze; computers keep them through it instead of blinking.
        if (sbn.key in shownWhileHidden) return true
        return Link.hasReady && LinkFeatures.notifications(context) && LinkDnd.showsThrough(context) && forwardable(context, sbn)
    }

    fun list(context: Context): JSONObject {
        val service = requireListener()
        val items = JSONArray()
        (active(service) + hiddenForComputers(service)).filter { forwardable(context, it) }.forEach {
            forwarded[it.key] = it.packageName
            items.put(toJson(context, it))
        }
        return JSONObject().put("items", items)
    }

    /**
     * The notifications whose apps the phone's status bar shows now, for a
     * computer that draws it ([MirrorStatusBar]): one per app, newest first,
     * at most [max]. Only what computers may see ([forwardable]), and no
     * silent ones, which Android keeps out of its status bar too. Empty while
     * notifications don't go to computers.
     */
    fun statusBarApps(context: Context, max: Int): List<StatusBarNotification> {
        if (!LinkFeatures.notifications(context)) return emptyList()
        val service = listener.get() ?: return emptyList()
        return active(service).asSequence()
            .filter { forwardable(context, it) && !silent(it) }
            .sortedByDescending { it.postTime }
            .distinctBy { it.packageName }
            .take(max)
            .toList()
    }

    /**
     * What FTW hides on the phone right now that computers still get, for
     * Show during Do Not Disturb. Empty when it does not apply.
     */
    private fun hiddenForComputers(service: NotificationListenerService): List<StatusBarNotification> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return emptyList()
        if (!LinkDnd.showsThrough(service)) return emptyList()
        val snoozed = runCatching { service.snoozedNotifications?.toList() }.getOrNull().orEmpty()
        // Same rules as what is showing: apps turned off for computers and deep mode's blocked apps stay back,
        // also for replies and buttons from a computer.
        return snoozed.filter { NotificationHider.isHidden(service, it.key) && forwardable(service, it) }
            .onEach { shownWhileHidden += it.key }
    }

    /**
     * Takes back what computers already show from apps that were just turned
     * off, and what is hidden on the phone once Show during Do Not Disturb no
     * longer applies.
     */
    fun retractTurnedOff(context: Context) {
        val off = Prefs(context).companionNotificationsOff
        val applies = LinkFeatures.notifications(context) && LinkDnd.showsThrough(context)
        val hidden = if (applies) emptySet<String>() else shownWhileHidden.toSet()
        shownWhileHidden -= hidden
        val gone = forwarded.filter { (key, pkg) -> pkg in off || key in hidden }.keys
        // An app turned off keeps none of its hidden ones on computers either.
        shownWhileHidden -= gone
        gone.forEach { retract(it) }
    }

    fun dismiss(key: String) {
        val service = listener.get() ?: return
        val sbn = runCatching { find(key) }.getOrNull() ?: return
        runCatching { service.cancelNotification(sbn.key) }
        onCancelledWhileHidden(sbn.key)
    }

    /**
     * FTW cleared [key] itself (a dismissal from a computer, or the Offers
     * filter holding it). Android may not report clearing one that is
     * snoozed, so computers that still show it hear it from here.
     */
    fun onCancelledWhileHidden(key: String) {
        if (shownWhileHidden.remove(key)) retract(key)
    }

    fun reply(key: String, text: String) {
        val sbn = find(key)
        val action = sbn.notification.actions.orEmpty().firstOrNull { action ->
            action.remoteInputs.orEmpty().any { it.allowFreeFormInput }
        } ?: throw LinkError.unsupported("This one has no reply box")
        val inputs = action.remoteInputs.filter { it.allowFreeFormInput }.toTypedArray()
        val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
        val fill = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(inputs, fill, results)
        runCatching { action.actionIntent.send(listener.get(), 0, fill) }
            .onFailure { throw LinkError.failed("The app did not take the reply") }
        // Answered on a computer is read: once the app has taken the reply, its own Mark as read, where it has one.
        val answered = heard(sbn)
        handler.postDelayed({ readAfterReply(key, answered) }, READ_AFTER_REPLY_MS)
    }

    /** Most apps settle their notification after a reply within this; Mark as read waits for that. */
    private const val READ_AFTER_REPLY_MS = 1_500L

    /** Marks [key] read unless a message came in after the one answered: that one is still unread. */
    private fun readAfterReply(key: String, answered: ConversationMatch.Heard) {
        val service = listener.get() ?: return
        val sbn = showing(service, key) ?: return
        if (!ConversationMatch.nothingNewer(answered, heard(sbn))) return
        val action = markReadAction(sbn.notification) ?: return
        runCatching { action.actionIntent.send() }
    }

    /**
     * The newest message from someone else a notification shows, its own
     * time, and which post of it this is, for [ConversationMatch.nothingNewer].
     * The post is known only when the listener saw this very one (its post
     * time agrees), so an update it missed never passes for no update.
     */
    private fun heard(sbn: StatusBarNotification): ConversationMatch.Heard {
        val n = sbn.notification
        val update = posts[sbn.key]?.takeIf { it.postTime == sbn.postTime }?.seq
        val style = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) }.getOrNull()
        val me = style?.user
        val newest = style?.messages.orEmpty()
            .filter { message ->
                val person = message.person ?: return@filter false
                // The phone's owner, where the app names them rather than leaving the sender out.
                !(me != null && ((me.key != null && person.key == me.key) || (me.name != null && person.name?.toString() == me.name?.toString())))
            }
            .maxOfOrNull { it.timestamp }
        return ConversationMatch.Heard(newest, n.`when`, update)
    }

    private fun markReadAction(n: Notification?): Notification.Action? = n?.actions.orEmpty().firstOrNull { action ->
        val semantic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) action.semanticAction else 0
        ConversationMatch.marksRead(semantic, action.title)
    }

    /** Packages that post a phone's text conversations: the default texting app and the usual ones. */
    private val TEXTING_APPS = setOf(
        "com.google.android.apps.messaging",
        "com.android.mms",
        "com.android.messaging",
        "com.samsung.android.messaging",
        "com.oneplus.mms",
    )

    /**
     * A conversation was read on a computer ([SmsReadSync]): the texting
     * app's notifications for it are pressed Mark as read where they have
     * that button, else cleared from the shade. Works whatever computers may
     * see of notifications: it only touches the texting app's own, for a
     * conversation the person just read. Says which it did.
     */
    fun readConversation(context: Context, people: List<ConversationMatch.Person>): String {
        val service = listener.get() ?: return SmsReadSync.NONE
        val apps = TEXTING_APPS + listOfNotNull(com.vkpdeveloper.ftw.otp.DefaultSmsApp.get(context))
        val homeCode = com.vkpdeveloper.ftw.helper.PhoneNumberHelper.localCallingCode(context)
        var how = SmsReadSync.NONE
        active(service)
            .filter { it.packageName in apps && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
            .filter { ConversationMatch.matches(people, shownConversation(it.notification), homeCode) }
            .forEach { sbn ->
                val action = markReadAction(sbn.notification)
                if (action != null && runCatching { action.actionIntent.send() }.isSuccess) {
                    how = SmsReadSync.BY_APP
                } else {
                    runCatching { service.cancelNotification(sbn.key) }
                    onCancelledWhileHidden(sbn.key)
                    if (how == SmsReadSync.NONE) how = SmsReadSync.CLEARED
                }
            }
        return how
    }

    /** What a texting app's notification says about its conversation, for [ConversationMatch]. */
    private fun shownConversation(n: Notification): ConversationMatch.Shown {
        val extras = n.extras
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val senders = buildList {
            style?.messages.orEmpty().forEach { message ->
                val person = message.person ?: return@forEach
                person.name?.toString()?.let(::add)
                person.uri?.let(::add)
            }
        }
        // The people the app lists for the conversation, apart from who wrote: each by its name and
        // address. The phone's owner, where the app lists them too, is not one of the thread's people.
        val me = style?.user
        val people = buildList<List<String>> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching {
                    @Suppress("DEPRECATION")
                    extras.getParcelableArrayList<android.app.Person>(Notification.EXTRA_PEOPLE_LIST)
                }.getOrNull().orEmpty().forEach { person ->
                    val owner = me != null && ((me.key != null && person.key == me.key) || (me.name != null && person.name?.toString() == me.name?.toString()))
                    if (!owner) add(listOfNotNull(person.name?.toString(), person.uri))
                }
            }
            @Suppress("DEPRECATION")
            extras.getStringArray(Notification.EXTRA_PEOPLE)?.forEach { add(listOf(it)) }
        }
        return ConversationMatch.Shown(
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
            conversationTitle = style?.conversationTitle?.toString() ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString().orEmpty(),
            group = style?.isGroupConversation == true,
            senders = senders,
            people = people,
        )
    }

    fun action(key: String, actionId: String) {
        val sbn = find(key)
        val action = sbn.notification.actions.orEmpty().getOrNull(actionId.toIntOrNull() ?: -1)
            ?: throw LinkError.notFound("That button is gone")
        runCatching { action.actionIntent.send() }
            .onFailure { throw LinkError.failed("The app did not take it") }
    }

    fun icon(context: Context, pkg: String): JSONObject {
        val drawable = runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()
            ?: throw LinkError.notFound()
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(bitmap))
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return JSONObject().put("data", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
    }

    /**
     * The live notification behind [key] while computers may still reach it:
     * it was forwarded, is still in the shade, and would still be forwarded
     * now (its app not turned off since, deep mode not holding it back).
     */
    fun reachable(context: Context, key: String): StatusBarNotification? {
        if (!forwarded.containsKey(key)) return null
        val service = listener.get() ?: return null
        return showing(service, key)?.takeIf { forwardable(context, it) }
            ?: hiddenForComputers(service).firstOrNull { it.key == key }
    }

    private fun requireListener(): NotificationListenerService =
        listener.get() ?: throw LinkError.denied("Notification access is off")

    private fun active(service: NotificationListenerService): List<StatusBarNotification> =
        runCatching { service.activeNotifications.toList() }.getOrDefault(emptyList())

    /**
     * [key] as the shade shows it now. Asks Android for that one alone, and
     * looks through the whole shade only when that finds nothing, in case a
     * phone answers the narrow question differently.
     */
    private fun showing(service: NotificationListenerService, key: String): StatusBarNotification? {
        val one = runCatching { service.getActiveNotifications(arrayOf(key)) }.getOrNull()
        return one?.firstOrNull { it?.key == key } ?: active(service).firstOrNull { it.key == key }
    }

    /**
     * A notification computers may act on: one this phone forwarded to them
     * that is still in the shade (or hidden for Show during Do Not Disturb)
     * and still forwardable now, so a guessed key never reaches apps turned
     * off for computers, held back by deep mode or never sent.
     */
    private fun find(key: String): StatusBarNotification {
        val service = requireListener()
        if (!forwarded.containsKey(key)) throw LinkError.notFound("That notification is gone")
        return showing(service, key)?.takeIf { forwardable(service, it) }
            ?: hiddenForComputers(service).firstOrNull { it.key == key }
            ?: throw LinkError.notFound("That notification is gone")
    }

    private fun forwardable(context: Context, sbn: StatusBarNotification): Boolean {
        val n = sbn.notification ?: return false
        if (!shareable(context, sbn)) return false
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        if (DeepModeManager.isBlockedApp(sbn.packageName) && DeepModeManager.isActive(context)) return false
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)
        return !title.isNullOrBlank() || !text.isNullOrBlank()
    }

    /**
     * Whether what [sbn] says may go to computers at all, now or for their
     * history: not this app's own, not from an app turned off for them, and
     * not ongoing, live, media or a call.
     */
    internal fun shareable(context: Context, sbn: StatusBarNotification): Boolean {
        val n = sbn.notification ?: return false
        if (sbn.packageName == context.packageName) return false
        if (sbn.packageName in Prefs(context).companionNotificationsOff) return false
        if (sbn.isOngoing || !sbn.isClearable) return false
        if (sbn.key in LiveLines.lines.value) return false
        if (n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return false
        if (n.category == Notification.CATEGORY_TRANSPORT || n.category == Notification.CATEGORY_CALL) return false
        return !n.extras.getString(Notification.EXTRA_TEMPLATE).orEmpty().contains("MediaStyle")
    }

    private fun toJson(context: Context, sbn: StatusBarNotification): JSONObject {
        val n = sbn.notification
        val extras = n.extras
        val messages = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)?.messages.orEmpty()
        val actions = JSONArray()
        n.actions.orEmpty().forEachIndexed { index, action ->
            if (action.remoteInputs.orEmpty().any { it.allowFreeFormInput }) return@forEachIndexed
            val title = action.title?.toString()?.takeIf { it.isNotBlank() } ?: return@forEachIndexed
            actions.put(JSONObject().put("id", index.toString()).put("title", title))
        }
        val canReply = n.actions.orEmpty().any { action -> action.remoteInputs.orEmpty().any { it.allowFreeFormInput } }
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.takeIf { it.isNotBlank() } ?: extras.getCharSequence(Notification.EXTRA_TEXT)
        return JSONObject()
            .put("key", sbn.key)
            .put("pkg", sbn.packageName)
            .put("appName", label(context, sbn.packageName))
            .put("title", extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty())
            .put("text", text?.toString().orEmpty())
            .put("time", sbn.postTime)
            .put("canReply", canReply)
            .put("actions", actions)
            .put("silent", silent(sbn))
            .put("dndSilenced", dndSilenced(context, sbn))
            .apply {
                if (messages.isNotEmpty()) {
                    put("messages", JSONArray().apply {
                        messages.takeLast(10).forEach { message ->
                            put(
                                JSONObject()
                                    .put("sender", message.person?.name?.toString().orEmpty())
                                    .put("text", message.text?.toString().orEmpty())
                                    .put("time", message.timestamp),
                            )
                        }
                    })
                }
            }
            .let { LinkRichNotifications.enrich(context, sbn, it) }
    }

    private fun silent(sbn: StatusBarNotification): Boolean {
        val ranking = ranking(sbn) ?: return false
        return ranking.importance < NotificationManager.IMPORTANCE_DEFAULT
    }

    /** Do Not Disturb is on and did not let this one through. Without a ranking there is no telling, so false. */
    private fun dndSilenced(context: Context, sbn: StatusBarNotification): Boolean {
        if (!LinkDnd.dndOn(context)) return false
        val ranking = ranking(sbn) ?: return false
        return !ranking.matchesInterruptionFilter()
    }

    private fun ranking(sbn: StatusBarNotification): NotificationListenerService.Ranking? {
        val service = listener.get() ?: return null
        val ranking = NotificationListenerService.Ranking()
        val found = runCatching { service.currentRanking.getRanking(sbn.key, ranking) }.getOrDefault(false)
        return ranking.takeIf { found }
    }

    fun label(context: Context, pkg: String): String = labels.getOrPut(pkg) {
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }
}

/**
 * When a burst of posts for one key goes out: [settle] after the latest, but
 * no later than [max] after the first, so one that keeps updating still shows.
 */
internal fun settleAt(first: Long, now: Long, settle: Long, max: Long): Long = minOf(now + settle, first + max)

package com.vkpdeveloper.ftw.link

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.content.edit
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.homeline.LiveLines
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * `notifHistory`: hands computers that keep a notification history the whole
 * text of every notification, so what an app deletes later can still be
 * found there. [LinkNotifications] shows computers what the shade shows, a
 * moment later; this reads each one the moment it comes, before the app, the
 * Offers filter or Do Not Disturb hiding can take it away, and keeps it
 * until every such computer has it, also while they are away.
 *
 * The phone keeps nothing for its own sake: only while a paired computer
 * that saves its history asked for it in the last [ASKED_WITHIN_MS], never
 * for apps turned off in Settings > Computers > Notifications, and each row
 * goes as soon as the computers have it. The file holds private words, so it
 * stays in the app's own storage, out of backups, and is never logged.
 */
object LinkNotifHistory {
    const val FEATURE = "notifHistory"
    const val REQUEST = "notif.history"
    /** Tells a computer there is more to ask for. */
    private const val NEWS = "notif.logged"

    private const val TAG = "LinkNotifHistory"
    private const val FILE = "notif_history.jsonl"
    private const val ASKERS = "link_notif_history"
    private const val ASKED_WITHIN_MS = 30L * 24 * 60 * 60_000
    /** A burst is told once. */
    private const val NEWS_AFTER_MS = 600L
    /** A bundle's own summary counts only when nothing it sums up shows by then. */
    private const val SUMMARY_AFTER_MS = 1_500L
    /** Lines appended past what is kept before the file is written anew. */
    private const val SLACK_CHARS = 500_000L

    /** Reads and keeps notifications one at a time, in the order they came. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val serial: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val lock = Any()
    private var book: NotifLogBook? = null
    private var appended = 0L
    private var news: Job? = null
    /**
     * No computer has asked and no file is left, so a notification needs no look at all.
     * Changed only under [lock]: [erase] sets it, and [open] clears it before there is a file again.
     */
    @Volatile internal var nobodyAsked = false
        private set
    /** A bundle's summary comes with the notifications it sums up, at most this long after one. */
    private const val SAME_BUNDLE_MS = 60_000L
    /** When a notification of each bundle last came, so its summary is not kept on top of it. */
    private val bundled = object : LinkedHashMap<String, Long>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 200
    }

    /** One computer that keeps a history: the number up to which it has everything, and when it last asked. */
    private class Asker(val fingerprint: String, val after: Long, val at: Long)

    // ---- as notifications come -------------------------------------------

    fun onConnected(service: NotificationListenerService) {
        val app = service.applicationContext
        Link.scope.launch(serial) {
            // What came while the listener was off is still in the shade.
            if (wanted(app)) shade(service).sortedBy { it.postTime }.forEach { keep(app, service, it) }
        }
    }

    fun onPosted(service: NotificationListenerService, sbn: StatusBarNotification) {
        if (nobodyAsked) return
        val app = service.applicationContext
        Link.scope.launch(serial) {
            if (wanted(app)) keep(app, service, sbn)
        }
    }

    private fun keep(context: Context, service: NotificationListenerService, sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (!LinkNotifications.shareable(context, sbn)) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) {
            Link.scope.launch(serial) {
                delay(SUMMARY_AFTER_MS)
                val summed = shade(service).any { it.key != sbn.key && it.groupKey == sbn.groupKey } ||
                    bundled[sbn.groupKey]?.let { sbn.postTime - it < SAME_BUNDLE_MS } == true
                if (!summed && wanted(context)) write(context, sbn)
            }
            return
        }
        bundled[sbn.groupKey] = sbn.postTime
        write(context, sbn)
    }

    private fun write(context: Context, sbn: StatusBarNotification) {
        val value = runCatching {
            NotifReader.read(sbn.key, sbn.packageName, LinkNotifications.label(context, sbn.packageName), sbn.postTime, sbn.notification)
        }.onFailure { Log.w(TAG, "Could not read one from ${sbn.packageName}", it) }.getOrNull() ?: return
        // Deep mode holds back what its blocked apps say until it ends, here too.
        if (store(context, value, held = heldBack(context, sbn.packageName))) tell(context)
    }

    /** False when it says nothing new. */
    internal fun store(context: Context, value: JSONObject, held: Boolean = false): Boolean = synchronized(lock) {
        val book = open(context)
        val row = book.add(value, System.currentTimeMillis(), held) ?: return false
        append(context, book, listOf(row))
        true
    }

    private fun tell(context: Context) {
        if (!Link.hasReady) return
        synchronized(lock) {
            if (news?.isActive == true) return
            news = Link.scope.launch {
                delay(NEWS_AFTER_MS)
                val keepers = askers(context).map { it.fingerprint }.toSet()
                Link.readyConnections.filter { it.fingerprint in keepers }.forEach { it.send(JSONObject().put("t", NEWS)) }
            }
        }
    }

    private fun shade(service: NotificationListenerService): List<StatusBarNotification> =
        runCatching { service.activeNotifications.toList() }.getOrNull().orEmpty().filterNotNull()

    private fun heldBack(context: Context, pkg: String) = DeepModeManager.isBlockedApp(pkg) && DeepModeManager.isActive(context)

    /** Whether some computer wants a history now; when none does any more, nothing stays behind. */
    private fun wanted(context: Context): Boolean {
        if (Prefs(context).companionEnabled && LinkFeatures.notifications(context) && askers(context).isNotEmpty()) return true
        synchronized(lock) { erase(context) }
        return false
    }

    // ---- as computers ask ------------------------------------------------

    /**
     * What [fingerprint] does not have yet. [m] says how far it has kept what
     * it got (`log`, `after`); that much is dropped once every computer has it.
     */
    fun answer(context: Context, fingerprint: String, m: JSONObject): JSONObject = synchronized(lock) {
        if (m.optBoolean("off")) {
            forget(context, fingerprint)
            return JSONObject().put("log", "").put("items", JSONArray()).put("last", 0)
        }
        val first = askers(context).none { it.fingerprint == fingerprint }
        val book = open(context)
        val after = if (m.optString("log") == book.name) m.optLong("after").coerceIn(0, book.last) else 0
        file(context).edit { putString(fingerprint, JSONObject().put("after", after).put("at", System.currentTimeMillis()).toString()) }
        // What the shade shows now is where a new history starts.
        if (first) LinkNotifications.listenerService()?.let(::onConnected)

        val off = Prefs(context).companionNotificationsOff
        val released = book.release { heldBack(context, it) }
        var changed = book.dropIf { it.pkg in off }
        changed = book.drop(askers(context).minOfOrNull { it.after } ?: after) || changed
        changed = book.trim(System.currentTimeMillis()) || changed
        if (changed) rewrite(context, book) else if (released.isNotEmpty()) append(context, book, released)

        val rows = book.after(after)
        JSONObject()
            .put("log", book.name)
            .put("items", JSONArray().apply { rows.forEach { put(JSONObject(it.text).put("n", it.n)) } })
            .put("last", rows.lastOrNull()?.n ?: after)
    }

    /** [fingerprint] keeps no history any more, or was unpaired. */
    fun forget(context: Context, fingerprint: String) = synchronized(lock) {
        file(context).edit { remove(fingerprint) }
        if (askers(context).isEmpty()) erase(context)
    }

    fun clear(context: Context) = synchronized(lock) {
        file(context).edit { clear() }
        erase(context)
    }

    private fun askers(context: Context): List<Asker> {
        val now = System.currentTimeMillis()
        return file(context).all.mapNotNull { (fingerprint, value) ->
            val json = runCatching { JSONObject(value as String) }.getOrNull() ?: return@mapNotNull null
            Asker(fingerprint, json.optLong("after"), json.optLong("at"))
        }.filter { now - it.at < ASKED_WITHIN_MS && LinkPermissions.allows(context, it.fingerprint, REQUEST) }
    }

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(ASKERS, Context.MODE_PRIVATE)

    // ---- on disk ---------------------------------------------------------

    private fun log(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)

    private fun open(context: Context): NotifLogBook {
        // Here, not only as a computer asks: a notification being kept as the last one leaves brings the file back.
        nobodyAsked = false
        book?.let { return it }
        val lines = runCatching { log(context).takeIf(File::exists)?.readLines() }.getOrNull().orEmpty()
        val name = lines.firstOrNull()?.let(NotifLogBook::nameIn)
        val opened = NotifLogBook(name ?: UUID.randomUUID().toString())
        if (name != null) lines.forEach(opened::restore)
        opened.trim(System.currentTimeMillis())
        book = opened
        rewrite(context, opened)
        return opened
    }

    private fun append(context: Context, book: NotifLogBook, rows: List<NotifLogBook.Row>) {
        val text = rows.joinToString("") { "${it.toLine()}\n" }
        appended += text.length
        if (appended > book.liveChars + SLACK_CHARS) return rewrite(context, book)
        runCatching { log(context).appendText(text) }.onFailure { Log.w(TAG, "Could not keep a notification", it) }
    }

    private fun rewrite(context: Context, book: NotifLogBook) {
        runCatching {
            val file = log(context)
            val fresh = File(file.path + ".new")
            fresh.writeText(book.toLines().joinToString("") { "$it\n" })
            check(fresh.renameTo(file))
        }.onFailure { Log.w(TAG, "Could not write the log", it) }
        appended = 0
    }

    private fun erase(context: Context) {
        book = null
        appended = 0
        runCatching {
            val log = log(context)
            val fresh = File(log.path + ".new")
            log.delete()
            fresh.delete()
            // One that asked before but may not now still counts: it can be allowed again without asking anew.
            nobodyAsked = file(context).all.isEmpty() && !log.exists() && !fresh.exists()
        }
    }

    /** For tests: as after the app was closed. */
    internal fun reopen() = synchronized(lock) { book = null }
}

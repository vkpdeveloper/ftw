package com.vkpdeveloper.ftw.link

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.provider.Telephony
import com.vkpdeveloper.ftw.link.phone.SmsStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * `readSync` for texts (full build, with Text messages on): a conversation
 * read on a computer is read on the phone, and one read on the phone is read
 * on computers.
 *
 * Android lets only the default texting app change a text's read flag, and
 * CalmOS is not one. What works without that role is the texting app's own
 * notification for the conversation: its Mark as read button, which Google
 * Messages and most texting apps carry and which reads the conversation in
 * that app too, or, with no such button, clearing it from the shade (the
 * texting app then still counts it unread). The other way, a watch on the
 * SMS store sees the texting app clear unread texts, and tells computers
 * that list `readSync` which threads.
 */
object SmsReadSync {
    const val FEATURE = "readSync"

    /** Pressed the texting app's Mark as read, cleared its notification, or found none for the thread. */
    const val BY_APP = "app"
    const val CLEARED = "cleared"
    const val NONE = "none"

    /** `sms.read` from a computer: the person read this thread there. */
    fun markRead(context: Context, threadId: Long): JSONObject {
        SmsStore.check(context)
        if (threadId <= 0) throw LinkError.notFound("That conversation is gone")
        val app = context.applicationContext
        val people = SmsStore.people(app, threadId).map { ConversationMatch.Person(it, LinkSms.nameFor(app, it)) }
        val how = if (people.isEmpty()) NONE else LinkNotifications.readConversation(app, people)
        return JSONObject().put("how", how)
    }

    /** Tells computers that list `readSync` which threads were read on the phone. */
    internal fun tell(threads: List<Long>) {
        if (threads.isEmpty()) return
        val text = JSONObject().put("t", "sms.read").put("threadIds", JSONArray(threads.map { it.toString() })).toString()
        Link.readyConnections.filter { FEATURE in it.remoteFeatures }.forEach { it.send(JSONObject(text)) }
    }
}

/**
 * While a computer is connected and texts are on, watches the SMS and MMS
 * stores for threads whose unread texts are all gone: the texting app marked
 * them read. A look that fails keeps the last one, so nothing is told then.
 */
object SmsReadWatcher {
    /** A read writes several rows; look once they settle. */
    private const val SETTLE_MS = 1_000L
    private val thread by lazy { HandlerThread("sms-read-watch").apply { start() } }
    private val handler by lazy { Handler(thread.looper) }
    private var observer: ContentObserver? = null
    private var app: Context? = null
    /** Unread per thread at the last look; only touched on [handler]'s thread. */
    private var last: Map<Long, Int> = emptyMap()
    private val check = Runnable { look() }

    @Synchronized
    fun start(context: Context) {
        if (observer != null || !SmsStore.ready(context)) return
        val appContext = context.applicationContext
        app = appContext
        val next = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                handler.removeCallbacks(check)
                handler.postDelayed(check, SETTLE_MS)
            }
        }
        handler.post {
            last = runCatching { SmsStore.unreadByThread(appContext) }.getOrDefault(emptyMap())
            // A stop before this ran leaves nothing to register.
            synchronized(this) {
                if (observer === next) runCatching {
                    val resolver = appContext.contentResolver
                    resolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, next)
                    resolver.registerContentObserver(Telephony.Mms.CONTENT_URI, true, next)
                    resolver.registerContentObserver(Uri.parse("content://mms-sms/"), true, next)
                }
            }
        }
        observer = next
    }

    @Synchronized
    fun stop(context: Context) {
        val current = observer ?: return
        observer = null
        handler.removeCallbacks(check)
        runCatching { context.applicationContext.contentResolver.unregisterContentObserver(current) }
    }

    private fun look() {
        val context = app ?: return
        if (observer == null || !SmsStore.ready(context)) return
        val now = runCatching { SmsStore.unreadByThread(context) }.getOrNull() ?: return
        val read = ConversationMatch.readSince(last, now)
        last = now
        SmsReadSync.tell(read)
    }
}

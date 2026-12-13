package com.vkpdeveloper.ftw.link

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.SmsMessage
import android.util.Log
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.link.phone.MmsWatcher
import com.vkpdeveloper.ftw.link.phone.SmsStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * `sms`: the phone's text messages, read from Android's SMS store and sent
 * through SmsManager by ftw itself (full build only, behind Settings >
 * Computers > Text messages). Adds contact names, and tells computers
 * about new texts while one is connected.
 */
object LinkSms {
    private const val TAG = "LinkSms"
    private val names = ConcurrentHashMap<String, String>()
    private val sender = Executors.newSingleThreadExecutor()
    /** When to look for a received text's stored row: after 1 s, then every 1.5 s, four looks in all. */
    private val FIND_DELAYS_MS = longArrayOf(1_000, 1_500, 1_500, 1_500)

    /** True while the Text messages switch is on and Android granted the SMS permissions. */
    fun ready(context: Context): Boolean = SmsStore.ready(context)

    /** Watches for new picture texts and texts read on the phone while a computer is connected and texts are on; stops otherwise. */
    fun sync(context: Context) {
        val app = context.applicationContext
        if (Link.hasReady && ready(app)) {
            MmsWatcher.start(app)
            SmsReadWatcher.start(app)
        } else {
            stop(app)
        }
    }

    fun stop(context: Context) {
        MmsWatcher.stop(context.applicationContext)
        SmsReadWatcher.stop(context.applicationContext)
    }

    fun threads(context: Context, limit: Int): JSONObject {
        SmsStore.check(context)
        val result = SmsStore.threads(context, limit.coerceIn(1, 200))
        val threads = result.optJSONArray("threads")
        if (threads != null) for (i in 0 until threads.length()) withName(context, threads.getJSONObject(i).also { LinkMms.withNames(context, it) })
        return result
    }

    fun messages(context: Context, threadId: Long, before: Long, limit: Int): JSONObject {
        SmsStore.check(context)
        val result = SmsStore.messages(context, threadId, before, limit.coerceIn(1, 200))
        val messages = result.optJSONArray("messages")
        if (messages != null) for (i in 0 until messages.length()) LinkMms.withNames(context, messages.getJSONObject(i))
        return result
    }

    /**
     * Hands the text to Android and answers at once. SmsManager can hold the
     * call for as long as there is no usable SIM, which would hang the
     * computer's request; Android queues and retries the text itself.
     */
    fun send(context: Context, address: String, body: String) {
        SmsStore.check(context)
        if (address.isBlank() || body.isBlank()) throw LinkError.failed("Add a number and words")
        val app = context.applicationContext
        sender.execute {
            runCatching { SmsStore.send(app, address, body) }
                .onFailure { Log.w(TAG, "send failed", it) }
        }
    }

    /** A new text or picture text: names added, then to every computer that may see texts. */
    fun deliver(context: Context, message: JSONObject) {
        val app = context.applicationContext
        withName(app, message)
        LinkMms.withNames(app, message)
        Link.broadcast(JSONObject().put("t", "sms.new").put("message", message))
    }

    /**
     * From ftw's SMS_RECEIVED receiver. While a computer is connected and
     * texts are on, the new text goes to it. The phone's texting app stores
     * the message a moment after this broadcast, so the stored row (with its
     * id and thread) is looked up shortly after; if it never shows up the
     * message still goes out without them.
     */
    fun onReceived(context: Context, parts: Array<out SmsMessage>, receiver: BroadcastReceiver) {
        if (parts.isEmpty() || !Link.hasReady || !ready(context)) return
        val address = parts.first().displayOriginatingAddress.orEmpty()
        val body = parts.joinToString("") { it.displayMessageBody.orEmpty() }
        val time = parts.first().timestampMillis
        val app = context.applicationContext
        val pending = receiver.goAsync()
        // Off the main thread: each look is a query of the SMS store.
        Link.scope.launch {
            try {
                var stored: JSONObject? = null
                for (delayMs in FIND_DELAYS_MS) {
                    delay(delayMs)
                    stored = runCatching { SmsStore.find(app, address, body, time) }.getOrNull()
                    if (stored != null) break
                }
                runCatching {
                    deliver(
                        app,
                        stored ?: JSONObject()
                            .put("id", "")
                            .put("threadId", 0)
                            .put("address", address)
                            .put("body", body)
                            .put("time", time)
                            .put("out", false),
                    )
                }
            } finally {
                pending.finish()
            }
        }
    }

    /** Adds `name` from the phone's contacts when ftw can read them. */
    private fun withName(context: Context, json: JSONObject) {
        val address = json.optString("address").takeIf { it.isNotBlank() } ?: return
        nameFor(context, address)?.let { json.put("name", it) }
    }

    /** The contact name for a number, cached while the session lasts. Null without contacts or a match. */
    fun nameFor(context: Context, address: String): String? {
        if (address.isBlank()) return null
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        if (!granted) return null
        val name = names.getOrPut(address) {
            runCatching {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address))
                context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull().orEmpty()
        }
        return name.ifEmpty { null }
    }
}

package com.vkpdeveloper.ftw.link.phone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.LinkError
import org.json.JSONArray
import org.json.JSONObject

/**
 * Text messages from Android's SMS store, in the protocol's `sms` shapes.
 * Picture and group texts come from [MmsStore]. Only the full build can
 * share them: it is the one that declares SEND_SMS.
 */
object SmsStore {
    /** How many of the newest texts the thread list looks through. */
    private const val SCAN_ROWS = 5000

    val permissions = arrayOf(
        Manifest.permission.READ_SMS,
        Manifest.permission.SEND_SMS,
        Manifest.permission.RECEIVE_SMS,
    )

    /** Settings > Computers > Text messages. */
    fun enabled(context: Context): Boolean = BuildConfig.PHONE_SYNC_FULL && Prefs(context).companionTexts

    fun granted(context: Context): Boolean = permissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    fun ready(context: Context): Boolean = enabled(context) && granted(context)

    /** Throws the error a computer gets while texts are off or not allowed. */
    fun check(context: Context) {
        if (!BuildConfig.PHONE_SYNC_FULL) throw LinkError.unsupported("This version of CalmOS can't share text messages")
        if (!enabled(context)) throw LinkError.denied("Text messages are off in Settings > Computers on the phone")
        if (!granted(context)) throw LinkError.denied("Allow text messages for CalmOS in Settings > Computers on the phone")
    }

    /** Newest message of each thread, newest thread first. */
    fun threads(context: Context, limit: Int): JSONObject {
        val byThread = LinkedHashMap<Long, JSONObject>()
        val byId = HashMap<Long, JSONObject>()
        val unread = HashMap<Long, Int>()
        newestFirst(
            context,
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.DATE, Telephony.Sms.READ, Telephony.Sms.TYPE),
            null,
            null,
            SCAN_ROWS,
        )?.use { cursor ->
            var scanned = 0
            while (cursor.moveToNext() && scanned++ < SCAN_ROWS) {
                val thread = cursor.getLong(1)
                if (cursor.getInt(3) == 0 && cursor.getInt(4) == Telephony.Sms.MESSAGE_TYPE_INBOX) {
                    unread[thread] = (unread[thread] ?: 0) + 1
                }
                if (thread in byThread || byThread.size >= limit) continue
                val json = JSONObject()
                    .put("threadId", thread)
                    .put("address", "")
                    .put("snippet", "")
                    .put("time", cursor.getLong(2))
                byThread[thread] = json
                byId[cursor.getLong(0)] = json
            }
        }
        addWords(context, byId)
        withMms(context, byThread, unread, limit)
        val threads = JSONArray()
        byThread.forEach { (thread, json) -> threads.put(json.put("unread", unread[thread] ?: 0)) }
        return JSONObject().put("threads", threads)
    }

    /** Fills in the sender and snippet of the texts in [byId], so only the ones shown have their words read. */
    private fun addWords(context: Context, byId: Map<Long, JSONObject>) {
        if (byId.isEmpty()) return
        context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY),
            "${Telephony.Sms._ID} IN (${byId.keys.joinToString(",") { "?" }})",
            byId.keys.map { it.toString() }.toTypedArray(),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val json = byId[cursor.getLong(0)] ?: continue
                json.put("address", cursor.getString(1).orEmpty())
                json.put("snippet", cursor.getString(2).orEmpty().take(200))
            }
        }
    }

    /**
     * Adds picture and group texts: threads whose newest message is an MMS,
     * MMS unread counts, and every person in a group thread. A store that
     * will not give MMS leaves the plain texts as they were.
     */
    private fun withMms(context: Context, byThread: LinkedHashMap<Long, JSONObject>, unread: HashMap<Long, Int>, limit: Int) {
        runCatching {
            val scan = MmsStore.scan(context, limit)
            scan.unread.forEach { (thread, count) -> unread[thread] = (unread[thread] ?: 0) + count }
            val newestMms = HashMap<Long, MmsStore.Row>()
            scan.newest.forEach { (thread, row) ->
                val sms = byThread[thread]
                if (sms != null && sms.optLong("time") >= row.time) return@forEach
                newestMms[thread] = row
                byThread[thread] = JSONObject()
                    .put("threadId", thread)
                    .put("address", sms?.optString("address").orEmpty())
                    .put("snippet", "Picture message")
                    .put("time", row.time)
            }
            val page = byThread.values.sortedByDescending { it.optLong("time") }.take(limit)
            byThread.clear()
            page.forEach { byThread[it.optLong("threadId")] = it }
            // Only threads that made the page need their MMS opened for a snippet.
            val shownMms = byThread.keys.mapNotNull { newestMms[it] }
            val snippets = runCatching { MmsStore.snippets(context, shownMms) }.getOrDefault(emptyMap())
            shownMms.forEach { row -> snippets[row.id]?.let { byThread[row.threadId]?.put("snippet", it) } }
            MmsStore.recipients(context, byThread.keys).forEach { (thread, people) ->
                val json = byThread[thread] ?: return@forEach
                if (json.optString("address").isBlank()) people.firstOrNull()?.let { json.put("address", it) }
                if (people.size > 1) json.put("addresses", JSONArray(people)).put("group", true)
            }
        }
    }

    fun messages(context: Context, threadId: Long, before: Long, limit: Int): JSONObject {
        val selection = buildString {
            append("${Telephony.Sms.THREAD_ID} = ?")
            if (before > 0) append(" AND ${Telephony.Sms.DATE} < ?")
        }
        val args = if (before > 0) arrayOf(threadId.toString(), before.toString()) else arrayOf(threadId.toString())
        val messages = JSONArray()
        newestFirst(
            context,
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE),
            selection,
            args,
            limit,
        )?.use { cursor ->
            while (cursor.moveToNext() && messages.length() < limit) messages.put(row(cursor))
        }
        val mms = runCatching { MmsStore.messages(context, threadId, before, limit) }.getOrDefault(emptyList())
        if (mms.isEmpty()) return JSONObject().put("messages", messages)
        val merged = (0 until messages.length()).map { messages.getJSONObject(it) } + mms
        return JSONObject().put("messages", JSONArray(merged.sortedByDescending { it.optLong("time") }.take(limit)))
    }

    private fun row(cursor: android.database.Cursor): JSONObject = JSONObject()
        .put("id", cursor.getLong(0).toString())
        .put("threadId", cursor.getLong(1))
        .put("address", cursor.getString(2).orEmpty())
        .put("body", cursor.getString(3).orEmpty())
        .put("time", cursor.getLong(4))
        .put("out", cursor.getInt(5) != Telephony.Sms.MESSAGE_TYPE_INBOX)

    /** The stored row for a message just received, once the phone's SMS app has written it. */
    fun find(context: Context, address: String, body: String, after: Long): JSONObject? {
        context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE),
            "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.BODY} = ? AND ${Telephony.Sms.DATE} >= ?",
            arrayOf(address, body, (after - 60_000).toString()),
            "${Telephony.Sms.DATE} DESC",
        )?.use { cursor -> if (cursor.moveToFirst()) return row(cursor) }
        return null
    }

    /**
     * Unread received texts and picture texts per thread. Only the default
     * texting app can change these flags; this reads them, to see when that
     * app marks a conversation read. Throws when either store can't be read,
     * so a partial count is never taken for texts read.
     */
    fun unreadByThread(context: Context): Map<Long, Int> {
        val unread = HashMap<Long, Int>()
        val sms = context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms.THREAD_ID),
            "${Telephony.Sms.READ} = 0 AND ${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_INBOX}",
            null,
            null,
        ) ?: throw IllegalStateException("The SMS store gave nothing")
        sms.use { cursor ->
            while (cursor.moveToNext()) cursor.getLong(0).let { unread[it] = (unread[it] ?: 0) + 1 }
        }
        val mms = context.contentResolver.query(
            Telephony.Mms.CONTENT_URI,
            arrayOf(Telephony.Mms.THREAD_ID),
            "${Telephony.Mms.READ} = 0 AND ${Telephony.Mms.MESSAGE_BOX} = ${Telephony.Mms.MESSAGE_BOX_INBOX}",
            null,
            null,
        ) ?: throw IllegalStateException("The MMS store gave nothing")
        mms.use { cursor ->
            while (cursor.moveToNext()) cursor.getLong(0).let { unread[it] = (unread[it] ?: 0) + 1 }
        }
        return unread
    }

    /** Everyone else in a thread, by number or sender id: from Android's thread table, else its texts. */
    fun people(context: Context, threadId: Long): List<String> {
        val listed = runCatching { MmsStore.recipients(context, listOf(threadId))[threadId] }.getOrNull().orEmpty()
        if (listed.isNotEmpty()) return listed
        val found = LinkedHashSet<String>()
        context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS),
            "${Telephony.Sms.THREAD_ID} = ?",
            arrayOf(threadId.toString()),
            "${Telephony.Sms.DATE} DESC",
        )?.use { cursor ->
            var looked = 0
            while (cursor.moveToNext() && looked++ < 50) cursor.getString(0)?.takeIf { it.isNotBlank() }?.let(found::add)
        }
        return found.toList()
    }

    /** Non-default SMS apps' sent messages are stored by Android itself. Callers check [granted] first. */
    @SuppressLint("MissingPermission")
    fun send(context: Context, address: String, body: String) {
        val manager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        val parts = manager.divideMessage(body)
        if (parts.size == 1) manager.sendTextMessage(address, null, body, null, null)
        else manager.sendMultipartTextMessage(address, null, parts, null, null)
    }
}

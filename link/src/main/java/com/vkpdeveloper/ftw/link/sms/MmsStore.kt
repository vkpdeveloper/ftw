package com.vkpdeveloper.ftw.link.sms

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.Telephony
import org.json.JSONArray
import org.json.JSONObject

/**
 * Picture and group texts (MMS) from Android's store, in the protocol's `sms`
 * shapes with the MMS fields added. Link is not the phone's texting app, so
 * the texting app downloads them; Link only reads what it stored. RCS chats
 * are not in this store and have no public API, so they never show.
 */
object MmsStore {
    private val MMS: Uri = Uri.parse("content://mms")
    private val PART: Uri = Uri.parse("content://mms/part")
    private val THREADS: Uri = Uri.parse("content://mms-sms/conversations?simple=true")
    private val CANONICAL: Uri = Uri.parse("content://mms-sms/canonical-addresses")

    // PduHeaders: who an address is on an MMS, and what kind of MMS a row is.
    private const val FROM = 137
    private const val TO = 151
    private const val CC = 130
    private const val NOTIFICATION_IND = 130

    /** Android writes the sender's own number this way on sent MMS. */
    private const val INSERT_ADDRESS = "insert-address-token"

    /** The newest MMS of each thread, newest first, and unread counts per thread. */
    class Scan(val newest: LinkedHashMap<Long, Row>, val unread: Map<Long, Int>)

    class Row(val id: Long, val threadId: Long, val time: Long, val box: Int, val type: Int)

    fun scan(context: Context, limit: Int): Scan {
        val newest = LinkedHashMap<Long, Row>()
        val unread = HashMap<Long, Int>()
        context.contentResolver.query(
            MMS,
            arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE, Telephony.Mms.READ, Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_TYPE),
            null,
            null,
            "${Telephony.Mms.DATE} DESC",
        )?.use { cursor ->
            var scanned = 0
            while (cursor.moveToNext() && scanned++ < 3000) {
                val thread = cursor.getLong(1)
                val box = cursor.getInt(4)
                if (cursor.getInt(3) == 0 && box == Telephony.Mms.MESSAGE_BOX_INBOX) unread[thread] = (unread[thread] ?: 0) + 1
                if (thread in newest || newest.size >= limit) continue
                newest[thread] = Row(cursor.getLong(0), thread, cursor.getLong(2) * 1000, box, cursor.getInt(5))
            }
        }
        return Scan(newest, unread)
    }

    /** What a thread list shows for an MMS: its words, else what it carries. */
    fun snippet(context: Context, row: Row): String {
        if (row.type == NOTIFICATION_IND) return "Picture message"
        val parts = parts(context, row.id)
        val text = text(context, parts)
        if (text.isNotBlank()) return text.take(200)
        val media = parts.firstOrNull { !it.isText && !it.isSmil }
        return when {
            media == null -> "Picture message"
            media.mime.startsWith("image/") -> "Photo"
            media.mime.startsWith("video/") -> "Video"
            media.mime.startsWith("audio/") -> "Audio"
            media.mime.contains("vcard", ignoreCase = true) -> "Contact"
            else -> "Attachment"
        }
    }

    /** MMS in one thread, newest first, older than [before] when it is set. */
    fun messages(context: Context, threadId: Long, before: Long, limit: Int): List<JSONObject> {
        val selection = buildString {
            append("${Telephony.Mms.THREAD_ID} = ?")
            // MMS dates are in seconds.
            if (before > 0) append(" AND ${Telephony.Mms.DATE} < ?")
        }
        val args = if (before > 0) arrayOf(threadId.toString(), ((before + 999) / 1000).toString()) else arrayOf(threadId.toString())
        val rows = ArrayList<Row>()
        context.contentResolver.query(
            MMS,
            arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE, Telephony.Mms.READ, Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_TYPE),
            selection,
            args,
            "${Telephony.Mms.DATE} DESC",
        )?.use { cursor ->
            while (cursor.moveToNext() && rows.size < limit) {
                rows += Row(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2) * 1000, cursor.getInt(4), cursor.getInt(5))
            }
        }
        return rows.filter { before <= 0 || it.time < before }.map { message(context, it) }
    }

    /** Received MMS stored since [afterId], oldest first, for new-message events. */
    fun newSince(context: Context, afterId: Long): List<JSONObject> {
        val rows = ArrayList<Row>()
        context.contentResolver.query(
            MMS,
            arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE, Telephony.Mms.READ, Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_TYPE),
            "${Telephony.Mms._ID} > ? AND ${Telephony.Mms.MESSAGE_BOX} = ? AND ${Telephony.Mms.MESSAGE_TYPE} != ?",
            arrayOf(afterId.toString(), Telephony.Mms.MESSAGE_BOX_INBOX.toString(), NOTIFICATION_IND.toString()),
            "${Telephony.Mms._ID} ASC",
        )?.use { cursor ->
            while (cursor.moveToNext() && rows.size < 20) {
                rows += Row(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2) * 1000, cursor.getInt(4), cursor.getInt(5))
            }
        }
        return rows.map { message(context, it) }
    }

    /** The highest MMS id stored now, so a watcher only reports what comes after. */
    fun lastId(context: Context): Long =
        context.contentResolver.query(MMS, arrayOf(Telephony.Mms._ID), null, null, "${Telephony.Mms._ID} DESC")
            ?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L

    private fun message(context: Context, row: Row): JSONObject {
        val incoming = row.box == Telephony.Mms.MESSAGE_BOX_INBOX
        val addresses = addresses(context, row.id)
        val from = addresses.firstOrNull { it.second == FROM }?.first
        val to = addresses.filter { it.second == TO || it.second == CC }.map { it.first }
        val json = JSONObject()
            .put("id", "mms:${row.id}")
            .put("threadId", row.threadId)
            .put("address", (if (incoming) from else to.firstOrNull()).orEmpty())
            .put("time", row.time)
            .put("out", !incoming)
            .put("mms", true)
        if (row.type == NOTIFICATION_IND) {
            // Not downloaded yet: the texting app fetches it when it can.
            return json.put("body", "").put("waiting", true)
        }
        val parts = parts(context, row.id)
        json.put("body", text(context, parts))
        val media = JSONArray()
        parts.filter { !it.isText && !it.isSmil }.forEach { part ->
            media.put(JSONObject().put("partId", part.id.toString()).put("mime", part.mime).apply { part.name?.let { put("name", it) } })
        }
        if (media.length() > 0) json.put("parts", media)
        if (to.size > 1) json.put("recipients", JSONArray(to))
        return json
    }

    class Part(val id: Long, val mime: String, val name: String?, val text: String?, val hasData: Boolean) {
        val isText get() = mime.startsWith("text/plain")
        val isSmil get() = mime == "application/smil"
    }

    private fun parts(context: Context, mmsId: Long): List<Part> {
        val parts = ArrayList<Part>()
        context.contentResolver.query(
            PART,
            arrayOf(Telephony.Mms.Part._ID, Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part.NAME, Telephony.Mms.Part.FILENAME, Telephony.Mms.Part.CONTENT_LOCATION, Telephony.Mms.Part.TEXT, Telephony.Mms.Part._DATA),
            "${Telephony.Mms.Part.MSG_ID} = ?",
            arrayOf(mmsId.toString()),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = listOf(2, 3, 4).firstNotNullOfOrNull { cursor.getString(it)?.takeIf(String::isNotBlank) }
                parts += Part(
                    id = cursor.getLong(0),
                    mime = cursor.getString(1).orEmpty().lowercase(),
                    name = name?.substringAfterLast('/')?.take(120),
                    text = cursor.getString(5),
                    hasData = !cursor.getString(6).isNullOrBlank(),
                )
            }
        }
        return parts
    }

    private fun text(context: Context, parts: List<Part>): String =
        parts.filter { it.isText }.joinToString("\n") { part ->
            part.text ?: if (part.hasData) {
                runCatching {
                    context.contentResolver.openInputStream(Uri.withAppendedPath(PART, part.id.toString()))
                        ?.use { it.readBytes().toString(Charsets.UTF_8) }
                }.getOrNull().orEmpty()
            } else ""
        }.trim()

    /** Every address on one MMS with its kind (from, to, cc). */
    private fun addresses(context: Context, mmsId: Long): List<Pair<String, Int>> {
        val list = ArrayList<Pair<String, Int>>()
        context.contentResolver.query(
            Uri.parse("content://mms/$mmsId/addr"),
            arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val address = cursor.getString(0)?.takeIf { it.isNotBlank() && it != INSERT_ADDRESS } ?: continue
                val type = cursor.getInt(1)
                if (type == FROM || type == TO || type == CC) list += address to type
            }
        }
        return list
    }

    /**
     * The other people in each thread, from Android's thread table. More than
     * one makes it a group text. Missing threads are left out.
     */
    fun recipients(context: Context, threadIds: Collection<Long>): Map<Long, List<String>> {
        if (threadIds.isEmpty()) return emptyMap()
        val ids = HashMap<Long, List<Long>>()
        val placeholders = threadIds.joinToString(",") { "?" }
        context.contentResolver.query(
            THREADS,
            arrayOf(Telephony.Threads._ID, Telephony.Threads.RECIPIENT_IDS),
            "${Telephony.Threads._ID} IN ($placeholders)",
            threadIds.map { it.toString() }.toTypedArray(),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                ids[cursor.getLong(0)] = cursor.getString(1).orEmpty().split(' ').mapNotNull { it.trim().toLongOrNull() }
            }
        }
        val all = ids.values.flatten().toSet()
        if (all.isEmpty()) return emptyMap()
        val canonical = HashMap<Long, String>()
        context.contentResolver.query(CANONICAL, arrayOf("_id", "address"), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                if (id in all) canonical[id] = cursor.getString(1).orEmpty()
            }
        }
        return ids.mapValues { (_, list) -> list.mapNotNull { canonical[it]?.takeIf(String::isNotBlank) } }
    }

    /** What one attachment is, before its bytes are asked for. */
    fun partInfo(context: Context, partId: Long): JSONObject? {
        context.contentResolver.query(
            PART,
            arrayOf(Telephony.Mms.Part._ID, Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part.NAME, Telephony.Mms.Part.FILENAME, Telephony.Mms.Part.CONTENT_LOCATION),
            "${Telephony.Mms.Part._ID} = ?",
            arrayOf(partId.toString()),
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return null
            val mime = cursor.getString(1).orEmpty().lowercase()
            if (mime.startsWith("text/") || mime == "application/smil") return null
            val name = listOf(2, 3, 4).firstNotNullOfOrNull { cursor.getString(it)?.takeIf(String::isNotBlank) }
            val size = runCatching {
                context.contentResolver.openFileDescriptor(Uri.withAppendedPath(PART, partId.toString()), "r")?.use { it.statSize }
            }.getOrNull() ?: -1L
            return JSONObject()
                .put("partId", partId.toString())
                .put("mime", mime)
                .put("size", size)
                .apply { name?.let { put("name", it.substringAfterLast('/').take(120)) } }
        }
        return null
    }

    /**
     * The attachment's bytes through a pipe, so a big picture never has to fit
     * in one Binder call. Only media parts: never the text or layout parts.
     */
    fun part(context: Context, partId: Long): ParcelFileDescriptor? {
        partInfo(context, partId) ?: return null
        val input = context.contentResolver.openInputStream(Uri.withAppendedPath(PART, partId.toString())) ?: return null
        val (read, write) = try {
            ParcelFileDescriptor.createPipe()
        } catch (e: Exception) {
            input.close()
            throw e
        }
        // The reader may stop early (a part too big for it, a dropped computer); a broken
        // pipe then ends this copy instead of crashing Link with an uncaught exception.
        Thread {
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { out -> input.use { it.copyTo(out) } }
            }
            runCatching { input.close() }
        }.apply { name = "mms-part" }.start()
        return read
    }
}

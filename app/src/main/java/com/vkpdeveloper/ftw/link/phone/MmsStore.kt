package com.vkpdeveloper.ftw.link.phone

import android.content.Context
import android.net.Uri
import android.provider.Telephony
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream

/**
 * Picture and group texts (MMS) from Android's store, in the protocol's `sms`
 * shapes with the MMS fields added. ftw is not the phone's texting app, so
 * the texting app downloads them; ftw only reads what it stored. RCS chats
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

    /** How many of the newest MMS the thread list looks through. */
    private const val SCAN_ROWS = 3000

    /** Android writes the sender's own number this way on sent MMS. */
    private const val INSERT_ADDRESS = "insert-address-token"

    /** The newest MMS of each thread, newest first, and unread counts per thread. */
    class Scan(val newest: LinkedHashMap<Long, Row>, val unread: Map<Long, Int>)

    class Row(val id: Long, val threadId: Long, val time: Long, val box: Int, val type: Int)

    fun scan(context: Context, limit: Int): Scan {
        val newest = LinkedHashMap<Long, Row>()
        val unread = HashMap<Long, Int>()
        newestFirst(
            context,
            MMS,
            arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE, Telephony.Mms.READ, Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_TYPE),
            null,
            null,
            SCAN_ROWS,
        )?.use { cursor ->
            var scanned = 0
            while (cursor.moveToNext() && scanned++ < SCAN_ROWS) {
                val thread = cursor.getLong(1)
                val box = cursor.getInt(4)
                if (cursor.getInt(3) == 0 && box == Telephony.Mms.MESSAGE_BOX_INBOX) unread[thread] = (unread[thread] ?: 0) + 1
                if (thread in newest || newest.size >= limit) continue
                newest[thread] = Row(cursor.getLong(0), thread, cursor.getLong(2) * 1000, box, cursor.getInt(5))
            }
        }
        return Scan(newest, unread)
    }

    /** Snippets for these thread rows by MMS id, from one parts query when the store takes it. */
    fun snippets(context: Context, rows: Collection<Row>): Map<Long, String> {
        val known = batchedParts(context, rows)
        return rows.associate { row ->
            row.id to runCatching { snippet(context, row, known?.get(row.id)) }.getOrDefault("Picture message")
        }
    }

    /** What a thread list shows for an MMS: its words, else what it carries. */
    fun snippet(context: Context, row: Row, known: List<Part>? = null): String {
        if (row.type == NOTIFICATION_IND) return "Picture message"
        val parts = known ?: parts(context, row.id)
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
        newestFirst(
            context,
            MMS,
            arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE, Telephony.Mms.READ, Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_TYPE),
            selection,
            args,
            limit,
        )?.use { cursor ->
            while (cursor.moveToNext() && rows.size < limit) {
                rows += Row(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2) * 1000, cursor.getInt(4), cursor.getInt(5))
            }
        }
        return messages(context, rows.filter { before <= 0 || it.time < before })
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
        return messages(context, rows)
    }

    /** The highest MMS id stored now, so a watcher only reports what comes after. */
    fun lastId(context: Context): Long =
        context.contentResolver.query(MMS, arrayOf(Telephony.Mms._ID), null, null, "${Telephony.Mms._ID} DESC")
            ?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L

    private fun messages(context: Context, rows: List<Row>): List<JSONObject> {
        val known = batchedParts(context, rows)
        return rows.map { message(context, it, known?.get(it.id)) }
    }

    private fun message(context: Context, row: Row, known: List<Part>?): JSONObject {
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
        val parts = known ?: parts(context, row.id)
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

    private val PART_COLUMNS = arrayOf(
        Telephony.Mms.Part._ID,
        Telephony.Mms.Part.CONTENT_TYPE,
        Telephony.Mms.Part.NAME,
        Telephony.Mms.Part.FILENAME,
        Telephony.Mms.Part.CONTENT_LOCATION,
        Telephony.Mms.Part.TEXT,
        Telephony.Mms.Part._DATA,
    )

    private fun parts(context: Context, mmsId: Long): List<Part> {
        val parts = ArrayList<Part>()
        context.contentResolver.query(PART, PART_COLUMNS, "${Telephony.Mms.Part.MSG_ID} = ?", arrayOf(mmsId.toString()), null)
            ?.use { cursor -> while (cursor.moveToNext()) parts += part(cursor) }
        return parts
    }

    /**
     * The parts of every downloaded MMS in [rows], by MMS id, in one query per
     * [PART_BATCH] messages instead of one per message. Null when the store
     * will not take it; a message missing from the map is asked for on its own,
     * as before.
     */
    private fun batchedParts(context: Context, rows: Collection<Row>): Map<Long, List<Part>>? {
        val ids = rows.filter { it.type != NOTIFICATION_IND }.map { it.id }.distinct()
        if (ids.size < 2) return null
        return runCatching {
            val found = ArrayList<Pair<Long, Part>>()
            ids.chunked(PART_BATCH).forEach { chunk ->
                val cursor = context.contentResolver.query(
                    PART,
                    PART_COLUMNS + Telephony.Mms.Part.MSG_ID,
                    "${Telephony.Mms.Part.MSG_ID} IN (${chunk.joinToString(",") { "?" }})",
                    chunk.map { it.toString() }.toTypedArray(),
                    null,
                ) ?: error("No parts cursor")
                cursor.use { while (it.moveToNext()) found += it.getLong(7) to part(it) }
            }
            groupParts(found)
        }.getOrNull()
    }

    private fun part(cursor: android.database.Cursor): Part {
        val name = listOf(2, 3, 4).firstNotNullOfOrNull { cursor.getString(it)?.takeIf(String::isNotBlank) }
        return Part(
            id = cursor.getLong(0),
            mime = cursor.getString(1).orEmpty().lowercase(),
            name = name?.substringAfterLast('/')?.take(120),
            text = cursor.getString(5),
            hasData = !cursor.getString(6).isNullOrBlank(),
        )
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

    /** Bytes of a part already known to be media, for the caller to read and close. */
    fun openMedia(context: Context, partId: Long): InputStream? =
        context.contentResolver.openInputStream(Uri.withAppendedPath(PART, partId.toString()))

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
     * The attachment's bytes, for the caller to read and close. Only media
     * parts: never the text or layout parts. Null when it is gone.
     */
    fun openPart(context: Context, partId: Long): InputStream? {
        partInfo(context, partId) ?: return null
        return openMedia(context, partId)
    }
}

/**
 * Texts or MMS newest first, cut at [limit] by the store itself so it does not
 * sort and send the rest. Android's texts store ignores a limit given as a
 * query argument, so it goes in the sort order. A store that refuses it there
 * is asked again without it: callers still stop at [limit] themselves.
 */
internal fun newestFirst(
    context: Context,
    uri: Uri,
    columns: Array<String>,
    selection: String?,
    args: Array<String>?,
    limit: Int,
): android.database.Cursor? {
    val resolver = context.contentResolver
    val order = "${Telephony.Sms.DATE} DESC"
    return runCatching { resolver.query(uri, columns, selection, args, "$order LIMIT $limit") }.getOrNull()
        ?: resolver.query(uri, columns, selection, args, order)
}

/** Far under SQLite's 999 bound arguments. */
internal const val PART_BATCH = 200

/** Parts by MMS id, each message's in the order the store gave them. */
internal fun groupParts(rows: List<Pair<Long, MmsStore.Part>>): Map<Long, List<MmsStore.Part>> =
    rows.groupBy({ it.first }, { it.second })

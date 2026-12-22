package com.vkpdeveloper.ftw.link

import org.json.JSONArray
import org.json.JSONObject

/**
 * What notifications said, waiting for the computers that keep a history
 * ([LinkNotifHistory]), as numbered rows in the order they came. Plain
 * Kotlin, so it is tested off the phone.
 *
 * A row holds a notification whole, as it read at that moment. One that
 * reads the same as its last row adds nothing, and one that still has
 * everything its last row had takes that row's place, so a chat that grows
 * message by message waits as one row. A post that dropped or changed
 * something is a row of its own: that is how a message deleted later stays.
 */
internal class NotifLogBook(
    val name: String,
    private val maxChars: Int = 2_000_000,
    private val keepMs: Long = 30L * 24 * 60 * 60_000,
) {
    /** [parts] are the messages or lines it holds, empty for a plain one. A [held] row has no number yet and is not handed out. */
    class Row(val n: Long, val at: Long, val pkg: String, val key: String, val held: Boolean, val value: JSONObject) {
        val text = value.toString()
        val parts: Set<String> = partsOf(value)
        val progress = value.optBoolean(PROGRESS)

        fun toLine(): String = JSONObject().put("n", n).put("at", at).put("held", held).put("v", value).toString()
    }

    private val rows = ArrayList<Row>()
    private var chars = 0L
    /** What each key last read, so the same post again adds nothing, also once its row is gone. */
    private val lastRead = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > KEYS
    }

    /** The highest number given out. */
    var last = 0L
        private set
    val size: Int get() = rows.size
    val liveChars: Long get() = chars

    /** Adds [value], a notification as [LinkNotifHistory] reads it; the row it made, or null when it says nothing new. */
    fun add(value: JSONObject, at: Long, held: Boolean = false): Row? {
        val key = value.optString("key")
        val read = readingOf(value)
        if (lastRead[key] == read) return null
        lastRead[key] = read
        val row = Row(if (held) 0 else ++last, at, value.optString("pkg"), key, held, value)
        place(row)
        trim(at)
        return row
    }

    /** Puts back a row read from disk, by the same rules. */
    fun restore(line: String) {
        val json = runCatching { JSONObject(line) }.getOrNull() ?: return
        if (!json.has("v")) {
            last = maxOf(last, json.optLong("last"))
            return
        }
        val value = json.optJSONObject("v") ?: return
        val row = Row(json.optLong("n"), json.optLong("at"), value.optString("pkg"), value.optString("key"), json.optBoolean("held"), value)
        // Released since: the held one before it was the same.
        if (!row.held) rows.firstOrNull { it.held && it.key == row.key && it.text == row.text }?.let(::take)
        place(row)
        last = maxOf(last, row.n)
        lastRead[row.key] = readingOf(value)
    }

    private fun place(row: Row) {
        val same = rows.filter { it.key == row.key && it.held == row.held }
        val before = same.lastOrNull()
        if (before != null && (covers(row, before) || same.size >= PER_KEY)) take(before)
        rows += row
        chars += row.text.length
    }

    private fun covers(row: Row, before: Row): Boolean =
        (before.progress && row.progress) || (before.parts.isNotEmpty() && row.parts.containsAll(before.parts))

    private fun take(row: Row) {
        if (rows.remove(row)) chars -= row.text.length
    }

    /** The rows after number [n], oldest first, up to about [maxChars] of them. */
    fun after(n: Long, maxChars: Int = PAGE_CHARS): List<Row> {
        val out = ArrayList<Row>()
        var size = 0
        for (row in rows) {
            if (row.held || row.n <= n) continue
            if (out.isNotEmpty() && size + row.text.length > maxChars) break
            size += row.text.length
            out += row
        }
        return out
    }

    /** Every computer has what is numbered up to [n]. True when that dropped something. */
    fun drop(n: Long): Boolean = dropIf { !it.held && it.n <= n }

    fun dropIf(gone: (Row) -> Boolean): Boolean {
        val leaving = rows.filter(gone)
        leaving.forEach(::take)
        return leaving.isNotEmpty()
    }

    /** Numbers the held rows [stillHeld] no longer holds, so they are handed out like the rest. Returns them. */
    fun release(stillHeld: (String) -> Boolean): List<Row> {
        val free = rows.filter { it.held && !stillHeld(it.pkg) }
        return free.map { held ->
            take(held)
            Row(++last, held.at, held.pkg, held.key, false, held.value).also {
                rows += it
                chars += it.text.length
            }
        }
    }

    /** Drops what waited too long, and the oldest once there is too much. True when that dropped something. */
    fun trim(now: Long): Boolean {
        var dropped = dropIf { now - it.at > keepMs }
        while (chars > maxChars && rows.size > 1) {
            take(rows.first())
            dropped = true
        }
        return dropped
    }

    /** All of it as lines, the first with its name and last number. */
    fun toLines(): List<String> = listOf(JSONObject().put("log", name).put("last", last).toString()) + rows.map { it.toLine() }

    companion object {
        /** Marks a notification with a progress bar, whose every step is not worth a row. */
        const val PROGRESS = "progress"
        private const val KEYS = 500
        /** A notification that keeps changing its words has at most this many rows waiting; its newest then takes the last one's place. */
        private const val PER_KEY = 60
        private const val PAGE_CHARS = 400_000

        /** The log's name on the first line of a file, or null when it is not one. */
        fun nameIn(line: String): String? = runCatching { JSONObject(line).optString("log") }.getOrNull()?.takeIf { it.isNotBlank() }

        private fun strings(array: JSONArray?): List<String> = (0 until (array?.length() ?: 0)).map { array!!.opt(it).toString() }

        /** Each message or line it holds; the same words twice count as two. */
        private fun partsOf(value: JSONObject): Set<String> {
            val seen = HashMap<String, Int>()
            return (strings(value.optJSONArray("messages")) + strings(value.optJSONArray("lines"))).mapTo(LinkedHashSet()) { part ->
                val nth = seen.merge(part, 1, Int::plus)
                "$nth\n$part"
            }
        }

        /** What it says, without when it was posted: a re-post has a new time. */
        private fun readingOf(value: JSONObject): String =
            listOf("title", "text", "messages", "lines").joinToString("\n") { value.opt(it)?.toString().orEmpty() }
    }
}

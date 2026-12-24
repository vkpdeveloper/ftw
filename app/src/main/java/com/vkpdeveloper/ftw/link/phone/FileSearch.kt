package com.vkpdeveloper.ftw.link.phone

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * `files.search`: shared storage by name, through MediaStore's index rather
 * than walking folders, so an answer comes in milliseconds. Every word must
 * be in the name; hidden files and anything in a hidden folder are left out.
 * Each hit goes through [FilesStore.resolve] like any path, and comes back
 * as the same `entry` `files.list` sends.
 */
object FileSearch {
    const val DEFAULT_LIMIT = 30
    const val MAX_LIMIT = 100

    /** At most this many words count; more only slow the query. */
    private const val MAX_WORDS = 5

    /** MediaStore's columns, spelled out so the query builder needs no Android to test. */
    @Suppress("DEPRECATION")
    private const val PATH = MediaStore.MediaColumns.DATA
    private const val NAME = MediaStore.MediaColumns.DISPLAY_NAME
    private const val MODIFIED = MediaStore.MediaColumns.DATE_MODIFIED
    private const val ADDED = MediaStore.MediaColumns.DATE_ADDED

    fun words(query: String): List<String> =
        query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(MAX_WORDS)

    /** [word] for a LIKE with `ESCAPE '\'`: its own %, _ and \ match themselves. */
    fun escapeLike(word: String): String = buildString {
        word.forEach { c ->
            if (c == '\\' || c == '%' || c == '_') append('\\')
            append(c)
        }
    }

    /**
     * The WHERE clause and its arguments: each word somewhere in the name, and
     * no `/.` anywhere in the path. [byPath] matches the words against the whole
     * path instead, for Android 9 and older, whose index often has no name for
     * files that aren't media; [matches] then keeps only names that hold them.
     */
    fun selection(words: List<String>, byPath: Boolean): Pair<String, Array<String>> {
        val column = if (byPath) PATH else NAME
        val clause = (words.map { "$column LIKE ? ESCAPE '\\'" } + "$PATH IS NOT NULL" + "$PATH NOT LIKE ?").joinToString(" AND ")
        val args = words.map { "%${escapeLike(it)}%" } + "%/.%"
        return clause to args.toTypedArray()
    }

    /** Whether [name] holds every word, ignoring case. */
    fun matches(name: String, words: List<String>): Boolean = words.all { name.contains(it, ignoreCase = true) }

    /**
     * How well [name] fits, lower first: the whole name (or the name without
     * its extension), then names that start with the first word, then a word
     * of the name that starts with it, then anywhere.
     */
    fun rank(name: String, words: List<String>): Int {
        val first = words.firstOrNull() ?: return 3
        val whole = words.joinToString(" ")
        val stem = name.substringBeforeLast('.', name)
        return when {
            name.equals(whole, ignoreCase = true) || stem.equals(whole, ignoreCase = true) -> 0
            name.startsWith(first, ignoreCase = true) -> 1
            name.split(' ', '_', '-', '.', '(', ')').any { it.startsWith(first, ignoreCase = true) } -> 2
            else -> 3
        }
    }

    /** One hit from the index: its path, its name (from the path when the index has none) and the time it was sorted by, in ms. */
    data class Hit(val path: String, val name: String, val time: Long)

    /** Best fit first, the newest among equals (the index's order), at most [limit]. */
    fun best(hits: List<Hit>, words: List<String>, limit: Int): List<Hit> {
        if (limit <= 0) return emptyList()
        val buckets = Array(4) { ArrayList<Hit>() }
        for (hit in hits) {
            if (hit.name.startsWith('.') || !matches(hit.name, words)) continue
            val bucket = buckets[rank(hit.name, words)]
            if (bucket.size < limit) bucket += hit
        }
        val result = ArrayList<Hit>(minOf(limit, hits.size))
        for (bucket in buckets) {
            for (hit in bucket) {
                result += hit
                if (result.size == limit) return result
            }
        }
        return result
    }

    fun search(context: Context, query: String, limit: Int): JSONObject {
        val words = words(query)
        val count = limit.coerceIn(1, MAX_LIMIT)
        val entries = JSONArray()
        if (words.isEmpty()) return JSONObject().put("entries", entries)
        val byPath = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        val fetch = count * 4
        val hits = query(context, selection(words, byPath), fetch, MODIFIED)
        best(hits, words, count).forEach { hit ->
            val file = runCatching { FilesStore.resolve(context, hit.path) }.getOrNull() ?: return@forEach
            if (file.exists()) entries.put(FilesStore.entry(file))
        }
        return JSONObject().put("entries", entries).apply { if (hits.size >= fetch) put("truncated", true) }
    }

    /**
     * `files.recent`: the files that came to the phone last (downloads,
     * screenshots, photos, what chats saved), newest first, each `entry` with
     * `added`, when it came. Folders and hidden files are left out.
     */
    fun recent(context: Context, limit: Int): JSONObject {
        val count = limit.coerceIn(1, MAX_LIMIT)
        val entries = JSONArray()
        // The index lists folders too, so it is asked for more than it will use.
        for (hit in query(context, selection(emptyList(), byPath = false), count * 10, ADDED)) {
            if (entries.length() >= count) break
            val file = runCatching { FilesStore.resolve(context, hit.path) }.getOrNull() ?: continue
            if (file.isFile) entries.put(FilesStore.entry(file).put("added", hit.time))
        }
        return JSONObject().put("entries", entries)
    }

    /** Newest first by [by], a column in seconds. */
    private fun query(context: Context, where: Pair<String, Array<String>>, fetch: Int, by: String): List<Hit> {
        val table = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(PATH, NAME, by)
        val order = "$by DESC"
        // Android 11's MediaStore refuses LIMIT in the sort order and takes it as an argument instead.
        val cursor: Cursor? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val args = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where.first)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, where.second)
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order)
                putInt(ContentResolver.QUERY_ARG_LIMIT, fetch)
            }
            context.contentResolver.query(table, projection, args, null)
        } else {
            context.contentResolver.query(table, projection, where.first, where.second, "$order LIMIT $fetch")
        }
        val hits = ArrayList<Hit>()
        cursor?.use {
            while (it.moveToNext() && hits.size < fetch) {
                val path = it.getString(0) ?: continue
                val name = it.getString(1)?.takeIf { n -> n.isNotEmpty() } ?: File(path).name
                hits += Hit(path, name, it.getLong(2) * 1000)
            }
        }
        return hits
    }
}

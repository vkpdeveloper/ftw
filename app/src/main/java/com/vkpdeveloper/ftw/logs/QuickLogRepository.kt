package com.vkpdeveloper.ftw.logs

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Appends typed log entries to weekly JSONL files under
 * `<root>/logs/<kind>/YYYY-Www.jsonl`, reusing the same file-as-truth root the
 * money log uses ([Prefs.moneyLogDirectoryUri]). Mirrors the
 * `MoneyLogRepository` write shape: one flat, greppable, user-owned file.
 */
class QuickLogRepository(private val context: Context) {
    private val prefs = Prefs(context)
    private val isoDateTime = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }
    private val weekFormat = SimpleDateFormat("yyyy-'W'ww", Locale.US).apply {
        timeZone = TimeZone.getDefault()
        calendar.firstDayOfWeek = Calendar.MONDAY
        calendar.minimalDaysInFirstWeek = 4
    }
    private val dayKeyFormat = SimpleDateFormat("EEEE yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }

    fun hasRoot(): Boolean = prefs.moneyLogDirectoryUri.isNotBlank()

    /** Distinct log kinds that have at least one file, sorted. */
    fun logKinds(): List<String> {
        val logs = logsDir() ?: return emptyList()
        return logs.listFiles()
            .filter { it.isDirectory && it.listFiles().any { f -> f.isFile && isLogFile(f.name) } }
            .mapNotNull { it.name }
            .sorted()
    }

    /**
     * Week files for one kind as (dateRangeLabel, relative-path) pairs, newest
     * first. Label looks like "25 May – 31 May" from the `YYYY-Www` filename.
     */
    fun weekFiles(kind: String): List<Pair<String, List<String>>> {
        val dir = logsDir()?.findFile(kind)?.takeIf { it.isDirectory } ?: return emptyList()
        return dir.listFiles()
            .filter { it.isFile && isLogFile(it.name) }
            .mapNotNull { file ->
                val name = file.name ?: return@mapNotNull null
                val week = name.substringBefore(".js")
                (weekRangeLabel(week) ?: week) to listOf("logs", kind, name)
            }
            .sortedByDescending { it.second.last() }
    }

    private fun isLogFile(name: String?): Boolean =
        name != null && (name.contains(".jsonl") || name.endsWith(".json"))

    private fun logsDir(): DocumentFile? {
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return null
        val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUri)) ?: return null
        return root.findFile("logs")?.takeIf { it.isDirectory }
    }

    /** "2026-W22" → "25 May – 31 May". */
    private fun weekRangeLabel(week: String): String? {
        val m = Regex("""^(\d{4})-W(\d{1,2})$""").find(week) ?: return null
        val cal = Calendar.getInstance().apply {
            firstDayOfWeek = Calendar.MONDAY
            minimalDaysInFirstWeek = 4
            clear()
            set(Calendar.YEAR, m.groupValues[1].toInt())
            set(Calendar.WEEK_OF_YEAR, m.groupValues[2].toInt())
            set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
        }
        val dayMonth = SimpleDateFormat("d MMM", Locale.US)
        val start = dayMonth.format(cal.time)
        cal.add(Calendar.DAY_OF_MONTH, 6)
        val end = dayMonth.format(cal.time)
        return "$start – $end"
    }

    /** Returns the set number for workouts (1, 2, …), null for other kinds. */
    fun append(entry: QuickLogEntry, now: Long = System.currentTimeMillis()): Result<Int?> = runCatching {
        validateEntry(entry)
        writeMutex.withLock { appendLocked(entry, now) }
    }

    private fun appendLocked(entry: QuickLogEntry, now: Long): Int? {
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
            ?: error("Select a log folder in Settings first")
        if (entry.kind == "workout") return appendWorkout(Uri.parse(rootUri), entry, now)
        val kindDir = kindDirectory(Uri.parse(rootUri), entry.kind)

        val fileName = "${weekFormat.format(Date(now))}.jsonl"
        val file = kindDir.findFile(fileName) ?: kindDir.createFile("application/octet-stream", fileName)
            ?: error("Could not create $fileName")

        val line = JSONObject()
            .put("at", isoDateTime.format(Date(now)))
            .put("kind", entry.kind)
            .apply {
                entry.value?.let { put("value", it) }
                entry.note?.let { put("note", it) }
            }
            .toString()

        val existing = context.contentResolver.openInputStream(file.uri)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        val payload = if (existing.isBlank()) "$line\n" else "${existing.trimEnd('\n')}\n$line\n"

        context.contentResolver.openOutputStream(file.uri, "wt")?.use {
            it.write(payload.toByteArray())
        } ?: error("Could not write $fileName")
        return null
    }

    /** Bounded structured read; callers never supply a relative path. */
    fun readEntries(
        kind: String,
        startDate: String?,
        endDate: String?,
        limit: Int,
    ): Result<QuickLogReadResult> = runCatching {
        require(kind in SUPPORTED_KINDS) { "Unsupported log kind" }
        require(limit in 1..MAX_READ_LIMIT) { "Limit must be between 1 and $MAX_READ_LIMIT" }
        writeMutex.withLock {
            val dir = logsDir()?.findFile(kind)?.takeIf { it.isDirectory }
                ?: return@withLock QuickLogReadResult(emptyList(), truncated = false)
            val files = dir.listFiles()
                .filter { it.isFile && isLogFile(it.name) }
                .sortedByDescending { it.name.orEmpty() }

            val entries = mutableListOf<QuickLogReadEntry>()
            var bytesRemaining = MAX_TOTAL_READ_BYTES
            var truncated = files.size > MAX_READ_FILES
            for (file in files.take(MAX_READ_FILES)) {
                if (bytesRemaining <= 0) {
                    truncated = true
                    break
                }
                val bounded = readBounded(file.uri, bytesRemaining)
                bytesRemaining -= bounded.bytesRead
                if (bounded.truncated) {
                    truncated = true
                    break
                }
                entries += if (kind == "workout") {
                    parseWorkoutEntries(bounded.text)
                } else {
                    parseJsonLines(bounded.text)
                }
            }
            val filtered = entries.asSequence()
                .filter { startDate == null || it.at.take(10) >= startDate }
                .filter { endDate == null || it.at.take(10) <= endDate }
                .sortedByDescending { it.at }
                .toList()
            QuickLogReadResult(
                entries = filtered.take(limit),
                truncated = truncated || filtered.size > limit,
            )
        }
    }

    /**
     * Workout sets are grouped by day inside the weekly file
     * `logs/workout/YYYY-Www.json`. The set number auto-increments per
     * exercise per day.
     */
    private fun appendWorkout(rootUri: Uri, entry: QuickLogEntry, now: Long): Int {
        val exercise = entry.exercise ?: error("Missing exercise")
        val kindDir = kindDirectory(rootUri, "workout")
        val fileName = "${weekFormat.format(Date(now))}.json"
        val file = kindDir.findFile(fileName) ?: kindDir.createFile("application/octet-stream", fileName)
            ?: error("Could not create $fileName")

        val existingText = context.contentResolver.openInputStream(file.uri)
            ?.bufferedReader()?.use { it.readText() }?.takeIf { it.isNotBlank() }
        val json = existingText?.let { JSONObject(it) }
            ?: JSONObject().put("week", weekFormat.format(Date(now))).put("days", JSONObject())
        val days = json.optJSONObject("days") ?: JSONObject().also { json.put("days", it) }

        val dayKey = dayKeyFormat.format(Date(now))
        val entries = days.optJSONArray(dayKey) ?: org.json.JSONArray().also { days.put(dayKey, it) }

        var setNumber = 0
        for (i in 0 until entries.length()) {
            if (entries.optJSONObject(i)?.optString("exercise")?.equals(exercise, ignoreCase = true) == true) setNumber++
        }
        setNumber++

        entries.put(
            JSONObject()
                .put("at", isoDateTime.format(Date(now)))
                .put("exercise", exercise)
                .put("reps", entry.value?.toInt() ?: 0)
                .put("set", setNumber)
                .apply { entry.note?.let { put("detail", it) } }
        )

        context.contentResolver.openOutputStream(file.uri, "wt")?.use {
            it.write(json.toString(2).toByteArray())
        } ?: error("Could not write $fileName")
        return setNumber
    }

    private fun kindDirectory(rootUri: Uri, kind: String): DocumentFile {
        val root = DocumentFile.fromTreeUri(context, rootUri)
            ?: error("Could not open selected log folder")
        if (!root.canWrite()) error("Selected folder is not writable")
        val logs = root.findFile("logs")?.takeIf { it.isDirectory }
            ?: root.createDirectory("logs")
            ?: error("Could not create logs folder")
        return logs.findFile(kind)?.takeIf { it.isDirectory }
            ?: logs.createDirectory(kind)
            ?: error("Could not create logs/$kind folder")
    }

    private fun validateEntry(entry: QuickLogEntry) {
        require(entry.kind in SUPPORTED_KINDS) { "Unsupported log kind" }
        require(entry.value == null || entry.value.isFinite()) { "Log value must be finite" }
        require(entry.note == null || entry.note.length <= MAX_NOTE_LENGTH) { "Log note is too long" }
        require(entry.exercise == null || entry.exercise.length <= MAX_EXERCISE_LENGTH) { "Exercise is too long" }
    }

    private fun parseJsonLines(text: String): List<QuickLogReadEntry> = text.lineSequence().mapNotNull { line ->
        val json = runCatching { JSONObject(line) }.getOrNull() ?: return@mapNotNull null
        val at = json.optString("at").takeIf { it.length >= 10 } ?: return@mapNotNull null
        QuickLogReadEntry(
            at = at,
            kind = json.optString("kind"),
            value = json.opt("value").let { if (it is Number) it.toDouble() else null },
            note = json.optString("note").takeIf { it.isNotBlank() },
        )
    }.toList()

    private fun parseWorkoutEntries(text: String): List<QuickLogReadEntry> {
        val days = runCatching { JSONObject(text).optJSONObject("days") }.getOrNull() ?: return emptyList()
        val out = mutableListOf<QuickLogReadEntry>()
        val keys = days.keys()
        while (keys.hasNext()) {
            val values = days.optJSONArray(keys.next()) ?: continue
            for (i in 0 until values.length()) {
                val json = values.optJSONObject(i) ?: continue
                val at = json.optString("at").takeIf { it.length >= 10 } ?: continue
                out += QuickLogReadEntry(
                    at = at,
                    kind = "workout",
                    value = json.optInt("reps").toDouble(),
                    note = json.optString("detail").takeIf { it.isNotBlank() },
                    exercise = json.optString("exercise").takeIf { it.isNotBlank() },
                    set = json.optInt("set").takeIf { it > 0 },
                )
            }
        }
        return out
    }

    private fun readBounded(uri: Uri, maxBytes: Int): BoundedText {
        val input = context.contentResolver.openInputStream(uri) ?: error("Could not read log file")
        return input.use { stream ->
            val output = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
            val buffer = ByteArray(8 * 1024)
            var total = 0
            var truncated = false
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (total + read > maxBytes) {
                    truncated = true
                    break
                }
                output.write(buffer, 0, read)
                total += read
            }
            BoundedText(output.toString(Charsets.UTF_8.name()), total, truncated)
        }
    }

    private data class BoundedText(val text: String, val bytesRead: Int, val truncated: Boolean)

    companion object {
        val SUPPORTED_KINDS: Set<String> = setOf("weight", "mood", "water", "reading", "journal", "workout")
        const val MAX_NOTE_LENGTH = 4_000
        const val MAX_EXERCISE_LENGTH = 120
        private const val MAX_READ_LIMIT = 100
        private const val MAX_READ_FILES = 64
        private const val MAX_TOTAL_READ_BYTES = 2 * 1024 * 1024
        private val writeMutex = ReentrantLock()
    }
}

data class QuickLogReadEntry(
    val at: String,
    val kind: String,
    val value: Double?,
    val note: String?,
    val exercise: String? = null,
    val set: Int? = null,
)

data class QuickLogReadResult(
    val entries: List<QuickLogReadEntry>,
    val truncated: Boolean,
)

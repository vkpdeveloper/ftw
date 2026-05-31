package com.vkpdeveloper.ftw.logs

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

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
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
            ?: error("Select a log folder in Settings first")
        if (entry.kind == "workout") return@runCatching appendWorkout(Uri.parse(rootUri), entry, now)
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
        null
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
}

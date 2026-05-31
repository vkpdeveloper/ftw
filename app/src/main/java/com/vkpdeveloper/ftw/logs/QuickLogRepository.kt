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

    fun hasRoot(): Boolean = prefs.moneyLogDirectoryUri.isNotBlank()

    /** Distinct log kinds that have at least one file, sorted. */
    fun logKinds(): List<String> {
        val logs = logsDir() ?: return emptyList()
        return logs.listFiles()
            .filter { it.isDirectory && it.listFiles().any { f -> f.isFile && f.name?.contains(".jsonl") == true } }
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
            .filter { it.isFile && (it.name?.contains(".jsonl") == true) }
            .mapNotNull { file ->
                val name = file.name ?: return@mapNotNull null
                val week = name.substringBefore(".jsonl")
                (weekRangeLabel(week) ?: week) to listOf("logs", kind, name)
            }
            .sortedByDescending { it.second.last() }
    }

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

    fun append(entry: QuickLogEntry, now: Long = System.currentTimeMillis()): Result<Unit> = runCatching {
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
            ?: error("Select a log folder in Settings first")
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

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

    /**
     * Current-week log files as (kind, relative-path) pairs, for the AI share
     * mode. Only kinds that have a file for this week are returned.
     */
    fun currentWeekFiles(now: Long = System.currentTimeMillis()): List<Pair<String, List<String>>> {
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return emptyList()
        val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUri)) ?: return emptyList()
        val logs = root.findFile("logs")?.takeIf { it.isDirectory } ?: return emptyList()
        val fileName = "${weekFormat.format(Date(now))}.jsonl"
        return logs.listFiles()
            .filter { it.isDirectory }
            .mapNotNull { dir ->
                val kind = dir.name ?: return@mapNotNull null
                if (dir.findFile(fileName)?.isFile == true) kind to listOf("logs", kind, fileName) else null
            }
            .sortedBy { it.first }
    }

    fun append(entry: QuickLogEntry, now: Long = System.currentTimeMillis()): Result<Unit> = runCatching {
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
            ?: error("Select a log folder in Settings first")
        val kindDir = kindDirectory(Uri.parse(rootUri), entry.kind)

        val fileName = "${weekFormat.format(Date(now))}.jsonl"
        val file = kindDir.findFile(fileName) ?: kindDir.createFile("application/json", fileName)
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

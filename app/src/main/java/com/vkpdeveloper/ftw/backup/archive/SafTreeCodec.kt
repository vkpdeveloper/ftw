package com.vkpdeveloper.ftw.backup.archive

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONObject

/**
 * Reads and writes everything under the FTW Root — `config.json`, the
 * `finance`, `logs` and `ai` subtrees, `habit.json` and `deep-work.json`.
 *
 * Deliberately a *recursive walk* rather than a list of known filenames. The
 * root's layout is owned by half a dozen unrelated stores (MoneyLogRepository,
 * QuickLogRepository, ChatHistoryRepository, SubscriptionStore,
 * MonthlySpendReportGenerator…), each free to change its naming. Walking means
 * backup coverage never silently falls behind a rename, and restore replays
 * whatever it finds at the same relative paths.
 *
 * Entries are stored in the archive under `saf/<relative path>`.
 */
object SafTreeCodec {

    const val PREFIX = "saf/"

    /** Text formats only — nothing here writes binaries into the root. */
    private val ALLOWED_EXTENSIONS = setOf("json", "jsonl", "md", "csv")

    /**
     * A single oversized file is almost certainly not ours (a user dropping a
     * video into the folder), and would blow up both the archive and the
     * device's cache. Skip rather than fail.
     */
    private const val MAX_FILE_BYTES = 8L * 1024 * 1024

    /** Guards against a symlink-ish provider loop or a pathological tree. */
    private const val MAX_DEPTH = 6

    data class Entry(val relativePath: String, val bytes: ByteArray) {
        // Data class equals/hashCode on a ByteArray compares references, which
        // would be misleading. Identity is the path.
        override fun equals(other: Any?): Boolean = other is Entry && other.relativePath == relativePath
        override fun hashCode(): Int = relativePath.hashCode()
    }

    data class Counts(
        val conversations: Int,
        val quickLogEntries: Int,
        val reports: Int,
        val financeFiles: Int,
        val transactions: Int,
    )

    fun rootDirectory(context: Context): DocumentFile? {
        val uri = Prefs(context).moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return null
        val root = DocumentFile.fromTreeUri(context, Uri.parse(uri)) ?: return null
        // Matches AppConfigStore.rootDirectory: an unwritable root is unusable,
        // which is the state a persisted SAF grant lands in after a reinstall.
        return root.takeIf { it.canWrite() }
    }

    /** Read the whole tree. Empty when no root is set — a valid, settings-only backup. */
    fun export(context: Context): List<Entry> {
        val root = rootDirectory(context) ?: return emptyList()
        val collected = mutableListOf<Entry>()
        walk(context, root, prefix = "", depth = 0, into = collected)
        return collected.sortedBy { it.relativePath }
    }

    fun counts(entries: List<Entry>): Counts = Counts(
        conversations = entries.count { it.relativePath.startsWith("ai/") },
        quickLogEntries = entries
            .filter { it.relativePath.startsWith("logs/") }
            .sumOf { entry -> String(entry.bytes, Charsets.UTF_8).lineSequence().count { it.isNotBlank() } },
        reports = entries.count { it.relativePath.startsWith("finance/reports/") },
        financeFiles = entries.count { it.relativePath.startsWith("finance/") },
        transactions = entries.sumOf(::transactionsIn),
    )

    /**
     * Count entries in a weekly spend file: `{weekStart, weekEnd, days: {
     * "yyyy-MM-dd": [ … ] }}`. Counted from the archived JSON rather than
     * `spents.db` so the number describes what is actually in this backup —
     * `spents.db` is derived and deliberately not included.
     */
    private fun transactionsIn(entry: Entry): Int {
        val name = entry.relativePath
        if (!name.startsWith("finance/") || !name.endsWith(".json")) return 0
        // Weekly files are named <weekStart>_<weekEnd>.json.
        if (!name.substringAfterLast('/').contains('_')) return 0
        return runCatching {
            val days = JSONObject(String(entry.bytes, Charsets.UTF_8)).optJSONObject("days")
                ?: return 0
            days.keys().asSequence().sumOf { day -> days.optJSONArray(day)?.length() ?: 0 }
        }.getOrDefault(0)
    }

    /**
     * Write entries back into the root, creating intermediate directories as
     * needed. Requires a writable root — callers must have completed the folder
     * step first, which is why the onboarding restore page sits *after* the
     * folder picker.
     */
    fun import(context: Context, entries: List<Entry>): Int {
        val root = rootDirectory(context) ?: return 0
        // Cache directories so a hundred finance files don't trigger a hundred
        // findFile() round trips through the document provider.
        val directories = mutableMapOf("" to root)
        var written = 0

        entries.sortedBy { it.relativePath }.forEach { entry ->
            val segments = entry.relativePath.split('/')
            val fileName = segments.last()
            val parentPath = segments.dropLast(1)
            val parent = ensureDirectory(directories, root, parentPath) ?: return@forEach

            val ok = runCatching {
                val existing = parent.findFile(fileName)?.takeIf { it.isFile }
                val target = existing ?: parent.createFile(mimeFor(fileName), fileName) ?: return@runCatching false
                // "wt" truncates: without it a shorter payload leaves trailing
                // bytes from the previous, longer file and the JSON won't parse.
                context.contentResolver.openOutputStream(target.uri, "wt")?.use { it.write(entry.bytes) }
                    ?: return@runCatching false
                true
            }.getOrElse {
                Log.w(TAG, "Could not restore ${entry.relativePath}", it)
                false
            }
            if (ok) written++
        }
        return written
    }

    private fun walk(
        context: Context,
        directory: DocumentFile,
        prefix: String,
        depth: Int,
        into: MutableList<Entry>,
    ) {
        if (depth > MAX_DEPTH) return
        val children = runCatching { directory.listFiles() }.getOrNull() ?: return
        children.forEach { child ->
            val name = child.name ?: return@forEach
            val path = if (prefix.isEmpty()) name else "$prefix/$name"
            when {
                child.isDirectory -> walk(context, child, path, depth + 1, into)
                child.isFile -> {
                    if (name.substringAfterLast('.', "").lowercase() !in ALLOWED_EXTENSIONS) return@forEach
                    if (child.length() > MAX_FILE_BYTES) {
                        Log.w(TAG, "Skipping oversized $path (${child.length()} bytes)")
                        return@forEach
                    }
                    val bytes = runCatching {
                        context.contentResolver.openInputStream(child.uri)?.use { it.readBytes() }
                    }.getOrNull() ?: return@forEach
                    into.add(Entry(path, bytes))
                }
            }
        }
    }

    private fun ensureDirectory(
        cache: MutableMap<String, DocumentFile>,
        root: DocumentFile,
        segments: List<String>,
    ): DocumentFile? {
        var current = root
        var path = ""
        for (segment in segments) {
            path = if (path.isEmpty()) segment else "$path/$segment"
            val cached = cache[path]
            if (cached != null) {
                current = cached
                continue
            }
            val next = runCatching {
                current.findFile(segment)?.takeIf { it.isDirectory } ?: current.createDirectory(segment)
            }.getOrNull() ?: return null
            cache[path] = next
            current = next
        }
        return current
    }

    private fun mimeFor(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "json" -> "application/json"
        "md" -> "text/markdown"
        "csv" -> "text/csv"
        // Matches QuickLogRepository, which creates .jsonl files this way.
        else -> "application/octet-stream"
    }

    private const val TAG = "SafTreeCodec"
}

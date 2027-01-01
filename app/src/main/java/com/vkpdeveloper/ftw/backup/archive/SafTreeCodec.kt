package com.vkpdeveloper.ftw.backup.archive

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.storage.FtwRoot
import org.json.JSONObject
import java.io.File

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

    fun rootDirectory(context: Context): DocumentFile? = FtwRoot.dir(context)

    /** Read the whole tree. Empty when the root is unreachable. */
    fun export(context: Context): List<Entry> {
        val root = rootDirectory(context) ?: return emptyList()
        val collected = mutableListOf<Entry>()
        walk(context, root.uri, prefix = "", depth = 0, into = collected)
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
     * needed. The root always exists (internal storage by default), so a
     * restore no longer has to wait on a folder picker.
     */
    fun import(context: Context, entries: List<Entry>): Int {
        val root = rootDirectory(context) ?: return 0
        // Cache directories so a hundred finance files don't trigger a hundred
        // lookups through the document provider.
        val directories = mutableMapOf("" to root)
        var written = 0

        entries.sortedBy { it.relativePath }.forEach { entry ->
            val segments = entry.relativePath.split('/')
            val fileName = segments.last()
            val parentPath = segments.dropLast(1)
            val parent = ensureDirectory(context, directories, root, parentPath) ?: return@forEach

            val ok = runCatching {
                val existing = FtwRoot.child(context, parent, fileName)?.takeIf { it.isFile }
                val target = existing ?: FtwRoot.createFile(context, parent, mimeFor(fileName), fileName)
                    ?: return@runCatching false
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
        directory: Uri,
        prefix: String,
        depth: Int,
        into: MutableList<Entry>,
    ) {
        if (depth > MAX_DEPTH) return
        children(context, directory).forEach { child ->
            val path = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
            if (child.isDirectory) {
                walk(context, child.uri, path, depth + 1, into)
                return@forEach
            }
            if (child.name.substringAfterLast('.', "").lowercase() !in ALLOWED_EXTENSIONS) return@forEach
            // Some providers leave the size out of a listing but give it for the file itself.
            val size = child.size ?: DocumentFile.fromSingleUri(context, child.uri)?.length() ?: 0L
            if (size > MAX_FILE_BYTES) {
                Log.w(TAG, "Skipping oversized $path ($size bytes)")
                return@forEach
            }
            val bytes = runCatching {
                context.contentResolver.openInputStream(child.uri)?.use { it.readBytes() }
            }.getOrNull() ?: return@forEach
            into.add(Entry(path, bytes))
        }
    }

    private class Child(val name: String, val uri: Uri, val isDirectory: Boolean, val size: Long?)

    /** All of [directory] in one query, where DocumentFile asks once per file and property. */
    private fun children(context: Context, directory: Uri): List<Child> {
        if (directory.scheme == "file") {
            return File(directory.path.orEmpty()).listFiles().orEmpty()
                .filter { it.isDirectory || it.isFile }
                .map { Child(it.name, Uri.fromFile(it), it.isDirectory, it.length()) }
        }
        val found = mutableListOf<Child>()
        runCatching {
            val listing =
                DocumentsContract.buildChildDocumentsUriUsingTree(directory, DocumentsContract.getDocumentId(directory))
            val columns = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            )
            context.contentResolver.query(listing, columns, null, null, null)?.use { rows ->
                while (rows.moveToNext()) {
                    val id = rows.getString(0) ?: continue
                    val name = rows.getString(1) ?: continue
                    val type = rows.getString(2)
                    if (type.isNullOrEmpty()) continue
                    found += Child(
                        name = name,
                        uri = DocumentsContract.buildDocumentUriUsingTree(directory, id),
                        isDirectory = type == DocumentsContract.Document.MIME_TYPE_DIR,
                        size = if (rows.isNull(3)) null else rows.getLong(3),
                    )
                }
            }
        }.onFailure { Log.w(TAG, "Could not list all of a folder", it) }
        return found
    }

    private fun ensureDirectory(
        context: Context,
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
                FtwRoot.child(context, current, segment)?.takeIf { it.isDirectory } ?: current.createDirectory(segment)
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

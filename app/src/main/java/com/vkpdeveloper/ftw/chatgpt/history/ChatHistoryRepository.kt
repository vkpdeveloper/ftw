package com.vkpdeveloper.ftw.chatgpt.history

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.util.AtomicFile
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachment
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.storage.FtwRoot
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.markdownPlainText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight list-row metadata for a persisted chat. [preview] is the first
 * line of the last answer; in search results it is the line that matched, with
 * the match at [highlight].
 */
data class ChatHistoryMeta(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val preview: String = "",
    val highlight: IntRange? = null,
)

/**
 * A fully restored chat: the exact API transcript (verbatim raw items so the
 * conversation resumes against the API precisely) plus the rendered UI messages
 * and the model/reasoning pinned to this chat.
 */
data class ChatHistoryRecord(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val model: String,
    val reasoningEffort: String,
    val persona: ChatGptPersona = ChatGptPersona(),
    val transcript: List<CodexInputItem>,
    val messages: List<ChatGptMessageUi>,
    /**
     * When this chat's system prompt was stamped, and where its send-window
     * starts. Both are part of the prompt-cache prefix: restoring them lets a
     * resumed chat rebuild the exact prefix it was using and keep reading from
     * its shard (the chat id is the cache key) instead of paying for a cold one.
     * 0 means "not recorded" — older files simply re-stamp on resume.
     */
    val promptStampedAtMs: Long = 0,
    val transcriptWindowStart: Int = 0,
)

/**
 * Persists AI conversations as one `{uuid}.json` file per chat under
 * `<root>/ai/`, reusing the same root the money log uses ([FtwRoot]). If the
 * root is unreachable, history is silently disabled: chat still works, nothing
 * persists.
 *
 * SAF DocumentFile IO is slow, so the history list never waits on it: every
 * chat's title and time are kept in a small index in app storage
 * ([INDEX_FILE]), shown as is, then [refresh]ed against the folder. A refresh
 * lists the folder with one bulk children query (name + lastModified) and
 * opens only the files the index doesn't know or that changed since.
 * Per-chat search text is cached for the session.
 */
class ChatHistoryRepository(private val context: Context) {

    private val cacheLock = Any()
    @Volatile private var fileIndex: List<FileEntry>? = null
    /** Every chat's list row, by id, with the file time it was read at. */
    private val rows = ConcurrentHashMap<String, IndexRow>()
    @Volatile private var rowsLoaded = false
    private val indexPath = File(context.filesDir, INDEX_FILE)
    private val indexFile = AtomicFile(indexPath)
    private val searchCache = ConcurrentHashMap<String, SearchDoc>()
    /** Where each chat's file was last seen, with the root it was seen in. */
    @Volatile private var seenFiles = "" to ConcurrentHashMap<String, Uri>()
    private val toolOutputs = ToolOutputStash(context)

    fun hasRoot(): Boolean = FtwRoot.dir(context) != null

    /** Persist (create or overwrite) a chat. Failures are swallowed (logged). */
    suspend fun save(record: ChatHistoryRecord): Boolean = withContext(Dispatchers.IO) {
        try {
            val seen = seenUris()
            val file = seen[record.id]?.let { fileAt(it, record.id) }
                ?: aiDirForWrite()?.let { FtwRoot.createFile(it, "application/json", "${record.id}.json") }
                ?: return@withContext false
            seen[record.id] = file.uri
            val json = record.toJson()
            // Raw tool outputs stay off the (possibly synced) root (C20).
            val outputs = toolOutputs.strip(json.getJSONArray("transcript"))
            context.contentResolver.openOutputStream(file.uri, "wt")?.use {
                it.write(json.toString().toByteArray())
            } ?: return@withContext false
            toolOutputs.put(record.id, outputs)
            // The row and search text are known from the record itself; drop the
            // file listing so the next one re-orders by the new modification time.
            synchronized(cacheLock) { fileIndex = null }
            loadRows()
            val preview = chatPreview(record.messages.map { it.role.name to it.text })
            rows[record.id] = IndexRow(ChatHistoryMeta(record.id, record.title, record.updatedAt, preview), file.lastModified())
            writeRows()
            searchCache[record.id] = record.toSearchDoc()
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to save chat ${record.id}", t)
            false
        }
    }

    /** Every chat as the index last saw it, newest first. Opens no chat file. */
    suspend fun cached(): List<ChatHistoryMeta> = withContext(Dispatchers.IO) {
        loadRows()
        sortedRows()
    }

    /**
     * The index checked against the folder: new and changed chats are read,
     * deleted ones dropped. [onRows] gets the list every [REFRESH_BATCH] chats
     * read, so a first run with no index still shows rows early.
     */
    suspend fun refresh(onRows: (List<ChatHistoryMeta>) -> Unit = {}): List<ChatHistoryMeta> =
        withContext(Dispatchers.IO) {
            loadRows()
            // An unreadable folder keeps the index: it may just be a slow provider.
            val entries = listFilesSorted() ?: return@withContext sortedRows()
            synchronized(cacheLock) { fileIndex = entries }
            var changed = rows.keys.retainAll(entries.mapTo(HashSet()) { it.id })
            var read = 0
            for (entry in entries) {
                if (rows[entry.id]?.modified == entry.lastModified) continue
                val meta = readMeta(entry) ?: continue
                rows[entry.id] = IndexRow(meta, entry.lastModified)
                changed = true
                if (++read % REFRESH_BATCH == 0) onRows(sortedRows())
            }
            if (changed) writeRows()
            sortedRows()
        }

    /**
     * Case-insensitive substring search over `title` + user/assistant message
     * text across ALL chats on disk. Tool calls/results/raw items are never
     * searched. Each result's preview is the matching line, so the list shows
     * why it matched; a title-only match keeps the usual preview. Results
     * ordered by `updatedAt` desc.
     */
    suspend fun search(query: String): List<ChatHistoryMeta> = withContext(Dispatchers.IO) {
        val needle = query.trim()
        if (needle.isBlank()) return@withContext emptyList()
        index().mapNotNull { entry ->
            val doc = searchCache[entry.id] ?: buildSearchDoc(entry)?.also { searchCache[entry.id] = it }
            doc?.match(needle)
        }.sortedByDescending { it.updatedAt }
    }

    /** Read and fully parse a single chat for resume. */
    suspend fun load(id: String): ChatHistoryRecord? = withContext(Dispatchers.IO) {
        try {
            val seen = seenUris()
            val json = seen[id]?.let { readJson(it) }
                ?: lookUpFile(id)?.let { file ->
                    seen[id] = file.uri
                    readJson(file.uri)
                }
                ?: return@withContext null
            json.optJSONArray("transcript")?.let { toolOutputs.restore(id, it) }
            parseRecord(json)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to load chat $id", t)
            null
        }
    }

    /** Removes a chat's file. False when it was not found or could not be deleted. */
    suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val seen = seenUris()
            val file = seen[id]?.let { fileAt(it, id) } ?: lookUpFile(id) ?: return@withContext false
            if (!file.delete()) return@withContext false
            seen.remove(id)
            toolOutputs.delete(id)
            synchronized(cacheLock) { fileIndex = null }
            loadRows()
            rows.remove(id)
            writeRows()
            searchCache.remove(id)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to delete chat $id", t)
            false
        }
    }

    /**
     * Chats saved before C20 still hold raw tool outputs: rewrite them with
     * stubs, oldest first so the recency order holds. The internal root also
     * gets each file's old time back.
     */
    suspend fun stripSavedToolOutputs() = withContext(Dispatchers.IO) {
        index().reversed().forEach { entry ->
            runCatching {
                val json = readText(entry.uri)?.let { JSONObject(it) } ?: return@runCatching
                val transcript = json.optJSONArray("transcript") ?: return@runCatching
                if (toolOutputs.strip(transcript).isEmpty()) return@runCatching
                context.contentResolver.openOutputStream(entry.uri, "wt")?.use { it.write(json.toString().toByteArray()) }
                if (entry.uri.scheme == "file") entry.uri.path?.let { File(it).setLastModified(entry.lastModified) }
            }.onFailure { Log.w(TAG, "Failed to strip tool outputs from ${entry.id}", it) }
        }
        synchronized(cacheLock) { fileIndex = null }
    }

    // ── internals ────────────────────────────────────────────────────────────

    private fun index(): List<FileEntry> {
        fileIndex?.let { return it }
        return synchronized(cacheLock) {
            fileIndex ?: (listFilesSorted() ?: emptyList()).also { fileIndex = it }
        }
    }

    private fun loadRows() {
        if (rowsLoaded) return
        synchronized(cacheLock) {
            if (rowsLoaded) return
            runCatching {
                val array = JSONArray(String(indexFile.readFully()))
                for (i in 0 until array.length()) {
                    val row = array.getJSONObject(i)
                    val id = row.getString("id")
                    // Rows written before previews existed are read again once.
                    val modified = if (row.has("preview")) row.optLong("modified") else -1L
                    val meta = ChatHistoryMeta(id, row.optString("title"), row.optLong("updatedAt"), row.optString("preview"))
                    rows.putIfAbsent(id, IndexRow(meta, modified))
                }
            }
            rowsLoaded = true
        }
    }

    private fun writeRows() = synchronized(cacheLock) {
        val array = JSONArray()
        rows.values.forEach {
            array.put(
                JSONObject()
                    .put("id", it.meta.id)
                    .put("title", it.meta.title)
                    .put("updatedAt", it.meta.updatedAt)
                    .put("preview", it.meta.preview)
                    .put("modified", it.modified),
            )
        }
        val out = indexFile.startWrite()
        try {
            out.write(array.toString().toByteArray())
            indexFile.finishWrite(out)
            sortedRows()
        } catch (t: Throwable) {
            indexFile.failWrite(out)
            Log.w(TAG, "Failed to write the history index", t)
        }
    }

    private fun sortedRows() = rows.values.map { it.meta }.sortedByDescending { it.updatedAt }.also { memory = indexPath to it }

    private fun seenUris(): ConcurrentHashMap<String, Uri> {
        val root = FtwRoot.uriString(context)
        return seenFiles.takeIf { it.first == root }?.second
            ?: ConcurrentHashMap<String, Uri>().also { seenFiles = root to it }
    }

    /** The file at [uri], unless a sync app deleted, renamed or replaced it since it was seen. */
    private fun fileAt(uri: Uri, id: String): DocumentFile? {
        val path = uri.path.takeIf { uri.scheme == "file" }
        val file = if (path != null) DocumentFile.fromFile(File(path)) else DocumentFile.fromSingleUri(context, uri)
        return file?.takeIf { it.isFile && it.name == "$id.json" }
    }

    /** On a custom root this asks the provider about one file after another until the name matches. */
    private fun lookUpFile(id: String): DocumentFile? =
        aiDirForRead()?.findFile("$id.json")?.takeIf { it.isFile }

    private fun listFilesSorted(): List<FileEntry>? {
        val root = FtwRoot.uriString(context)
        val entries = queryFilesSorted() ?: return null
        seenFiles = root to entries.associateTo(ConcurrentHashMap<String, Uri>()) { it.id to it.uri }
        return entries
    }

    /** Single bulk children query → (id, uri, lastModified), newest first. Null when the folder can't be listed. */
    private fun queryFilesSorted(): List<FileEntry>? {
        val dir = aiDirForRead() ?: return emptyList()
        // The bulk query below is a SAF-tree API. The internal root is plain
        // files, where listFiles() is already cheap.
        val rootUriString = Prefs(context).moneyLogDirectoryUri.takeIf { it.isNotBlank() }
            ?: return dir.listFiles()
                .filter { it.isFile && it.name?.endsWith(".json") == true }
                .map { file ->
                    FileEntry(
                        id = file.name.orEmpty().removeSuffix(".json"),
                        uri = file.uri,
                        lastModified = file.lastModified().coerceAtLeast(0L),
                    )
                }
                .sortedByDescending { it.lastModified }
        val treeUri = Uri.parse(rootUriString)
        val childrenUri = runCatching {
            DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri,
                DocumentsContract.getDocumentId(dir.uri),
            )
        }.getOrNull() ?: return null
        val out = mutableListOf<FileEntry>()
        val listed = runCatching {
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    if (!name.endsWith(".json")) continue
                    val lastModified = if (cursor.isNull(2)) 0L else cursor.getLong(2)
                    out += FileEntry(
                        id = name.removeSuffix(".json"),
                        uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId),
                        lastModified = lastModified,
                    )
                }
            }
        }.onFailure { Log.w(TAG, "Failed to list ai/ directory", it) }
        if (listed.isFailure) return null
        return out.sortedByDescending { it.lastModified }
    }

    private fun readMeta(entry: FileEntry): ChatHistoryMeta? {
        val text = readText(entry.uri) ?: return null
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        return ChatHistoryMeta(
            id = json.optString("id").ifBlank { entry.id },
            title = json.optString("title").ifBlank { "Untitled chat" },
            updatedAt = json.optLong("updatedAt", entry.lastModified),
            preview = chatPreview(json.messagePairs()),
        )
    }

    private fun JSONObject.messagePairs(): List<Pair<String, String>> {
        val arr = optJSONArray("messages") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { it.optString("role") to it.optString("text") }
        }
    }

    private fun buildSearchDoc(entry: FileEntry): SearchDoc? {
        val text = readText(entry.uri) ?: return null
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        return searchDoc(
            id = json.optString("id").ifBlank { entry.id },
            title = json.optString("title"),
            updatedAt = json.optLong("updatedAt", entry.lastModified),
            messages = json.messagePairs(),
        )
    }

    private fun parseRecord(json: JSONObject): ChatHistoryRecord? {
        val id = json.optString("id").takeIf { it.isNotBlank() } ?: return null

        val transcriptArr = json.optJSONArray("transcript") ?: JSONArray()
        val transcript = ArrayList<CodexInputItem>(transcriptArr.length())
        for (i in 0 until transcriptArr.length()) {
            transcriptArr.optJSONObject(i)?.let { transcript += CodexInputItem.Raw(it.toString()) }
        }

        val messagesArr = json.optJSONArray("messages") ?: JSONArray()
        val messages = ArrayList<ChatGptMessageUi>(messagesArr.length())
        for (i in 0 until messagesArr.length()) {
            val obj = messagesArr.optJSONObject(i) ?: continue
            val role = runCatching { ChatGptMessageUi.Role.valueOf(obj.optString("role")) }.getOrNull() ?: continue
            messages += ChatGptMessageUi(
                id = UUID.randomUUID().toString(),
                role = role,
                text = obj.optString("text"),
                createdAt = obj.optLong("createdAt", 0L),
                toolName = obj.optString("toolName").takeIf { it.isNotBlank() },
                toolStatus = obj.optString("toolStatus").takeIf { it.isNotBlank() }
                    ?.let { runCatching { ChatGptMessageUi.ToolStatus.valueOf(it) }.getOrNull() },
                approvalWaitMs = obj.optLong("approvalWaitMs", 0L),
                toolLabel = obj.optString("toolLabel").takeIf(String::isNotBlank),
                // Chats saved before attachments simply have none.
                attachments = ChatAttachment.listFromJson(obj.optJSONArray("attachments")),
            )
        }

        return ChatHistoryRecord(
            id = id,
            title = json.optString("title"),
            createdAt = json.optLong("createdAt"),
            updatedAt = json.optLong("updatedAt"),
            model = json.optString("model"),
            reasoningEffort = json.optString("reasoningEffort").ifBlank { "medium" },
            persona = ChatGptPersona.fromJson(json.optJSONObject("persona")),
            transcript = transcript,
            messages = messages,
            promptStampedAtMs = json.optLong("promptStampedAtMs", 0),
            transcriptWindowStart = json.optInt("transcriptWindowStart", 0)
                .coerceIn(0, transcript.size),
        )
    }

    private fun readText(uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
    }.getOrNull()

    private fun readJson(uri: Uri): JSONObject? = readText(uri)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun aiDirForRead(): DocumentFile? =
        FtwRoot.readableDir(context)?.findFile(DIR_NAME)?.takeIf { it.isDirectory }

    private fun aiDirForWrite(): DocumentFile? = FtwRoot.subDirectory(context, DIR_NAME)

    private fun ChatHistoryRecord.toJson(): JSONObject {
        val transcriptArr = JSONArray()
        transcript.forEach { transcriptArr.put(it.toJson()) }
        val messagesArr = JSONArray()
        messages.forEach { message ->
            messagesArr.put(
                JSONObject()
                    .put("role", message.role.name)
                    .put("text", message.text)
                    .put("createdAt", message.createdAt)
                    .apply {
                        message.toolName?.let { put("toolName", it) }
                        message.toolStatus?.let { put("toolStatus", it.name) }
                        if (message.approvalWaitMs > 0) put("approvalWaitMs", message.approvalWaitMs)
                        message.toolLabel?.let { put("toolLabel", it) }
                        if (message.attachments.isNotEmpty()) {
                            put("attachments", JSONArray().apply { message.attachments.forEach { put(it.toJson()) } })
                        }
                    },
            )
        }
        return JSONObject()
            .put("id", id)
            .put("title", title)
            .put("createdAt", createdAt)
            .put("updatedAt", updatedAt)
            .put("model", model)
            .put("reasoningEffort", reasoningEffort)
            .put("persona", persona.toJson())
            .put("promptStampedAtMs", promptStampedAtMs)
            .put("transcriptWindowStart", transcriptWindowStart)
            .put("transcript", transcriptArr)
            .put("messages", messagesArr)
    }

    private fun ChatHistoryRecord.toSearchDoc(): SearchDoc =
        searchDoc(id, title, updatedAt, messages.map { it.role.name to it.text })

    private fun searchDoc(id: String, title: String, updatedAt: Long, messages: List<Pair<String, String>>): SearchDoc {
        // Plain text, so a snippet never shows markdown marks.
        val body = messages
            .filter { (role, _) -> role == ROLE_USER || role == ROLE_ASSISTANT }
            .joinToString("\n") { (_, text) -> markdownPlainText(text) }
        return SearchDoc(id, title.ifBlank { "Untitled chat" }, updatedAt, body, chatPreview(messages))
    }

    private data class FileEntry(val id: String, val uri: Uri, val lastModified: Long)

    private data class IndexRow(val meta: ChatHistoryMeta, val modified: Long)

    private data class SearchDoc(
        val id: String,
        val title: String,
        val updatedAt: Long,
        val body: String,
        val preview: String,
    ) {
        fun match(needle: String): ChatHistoryMeta? {
            val at = body.indexOf(needle, ignoreCase = true)
            if (at >= 0) {
                val (line, highlight) = snippet(body, at, needle.length)
                return ChatHistoryMeta(id, title, updatedAt, line, highlight)
            }
            if (!title.contains(needle, ignoreCase = true)) return null
            return ChatHistoryMeta(id, title, updatedAt, preview)
        }
    }

    companion object {
        private const val TAG = "ChatHistoryRepo"
        private const val DIR_NAME = "ai"
        private const val ROLE_USER = "USER"
        private const val ROLE_ASSISTANT = "ASSISTANT"
        private const val INDEX_FILE = "chat_history_index.json"
        private const val REFRESH_BATCH = 20

        @Volatile private var memory: Pair<File, List<ChatHistoryMeta>>? = null

        private const val PREVIEW_MAX = 140
        private const val SNIPPET_BEFORE = 30
        private const val SNIPPET_AFTER = 60

        /**
         * The row's second line: the first line of the last answer, or of the
         * last message when no answer came. [messages] are (role, markdown).
         */
        internal fun chatPreview(messages: List<Pair<String, String>>): String {
            val last = messages.lastOrNull { (role, text) -> role == ROLE_ASSISTANT && text.isNotBlank() }
                ?: messages.lastOrNull { (role, text) -> role == ROLE_USER && text.isNotBlank() }
                ?: return ""
            return markdownPlainText(last.second).lineSequence()
                .map(String::trim)
                .firstOrNull(String::isNotEmpty)
                .orEmpty()
                .take(PREVIEW_MAX)
        }

        /**
         * The line around a match, cut to [SNIPPET_BEFORE] characters before it
         * and [SNIPPET_AFTER] after, with "..." where it was cut, and where the
         * match sits in the result.
         */
        internal fun snippet(text: String, at: Int, length: Int): Pair<String, IntRange> {
            val lineStart = text.lastIndexOf('\n', at - 1) + 1
            val lineEnd = text.indexOf('\n', at + length).let { if (it < 0) text.length else it }
            // Cut at spaces where there is one, so the snippet never starts or ends mid-word.
            var from = maxOf(lineStart, at - SNIPPET_BEFORE)
            if (from > lineStart) text.indexOf(' ', from).takeIf { it in from until at }?.let { from = it + 1 }
            var to = minOf(lineEnd, at + length + SNIPPET_AFTER)
            if (to < lineEnd) text.lastIndexOf(' ', to).takeIf { it >= at + length }?.let { to = it }
            val raw = text.substring(from, to)
            val leading = raw.length - raw.trimStart().length
            val head = if (from > lineStart) "..." else ""
            val tail = if (to < lineEnd) "..." else ""
            val start = head.length + at - from - leading
            return head + raw.trim() + tail to (start until start + length)
        }

        /**
         * The list as this process last read or wrote it, with no IO. The chat
         * page often creates the view model, so without this a fresh process
         * would paint one empty frame while the index is read.
         */
        fun lastRows(context: Context): List<ChatHistoryMeta> =
            memory?.takeIf { it.first == File(context.filesDir, INDEX_FILE) }?.second.orEmpty()

        /** Reads the index into [lastRows] off the main thread. */
        fun warm(context: Context) {
            val app = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch { ChatHistoryRepository(app).cached() }
        }
    }
}

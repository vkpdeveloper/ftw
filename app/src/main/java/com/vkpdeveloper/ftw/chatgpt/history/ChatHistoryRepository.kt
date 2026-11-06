package com.vkpdeveloper.ftw.chatgpt.history

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.storage.FtwRoot
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.markdownPlainText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Lightweight list-row metadata for a persisted chat. */
data class ChatHistoryMeta(
    val id: String,
    val title: String,
    val updatedAt: Long,
    // The last answer, one line; in search, the text around the match (C32).
    val preview: String = "",
    // Where the match sits in [preview], to show it bold.
    val match: IntRange? = null,
)

/** One page of the recency list plus the total number of chats on disk. */
data class ChatHistoryPage(
    val items: List<ChatHistoryMeta>,
    val total: Int,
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
    /** The pinned "Earlier in this chat" lines for that window, part of the same prefix (C41). */
    val earlierSummary: String? = null,
)

/**
 * Persists AI conversations as one `{uuid}.json` file per chat under
 * `<root>/ai/`, reusing the same root the money log uses ([FtwRoot]). If the
 * root is unreachable, history is silently disabled: chat still works, nothing
 * persists.
 *
 * SAF DocumentFile IO is slow, so listing a custom root uses a single bulk
 * children query (name + lastModified) to order by recency without touching
 * file contents; the internal root lists straight off the filesystem. Only the
 * visible page's files are read+parsed for their titles. Parsed metadata and
 * per-chat search text are cached for the session so re-opening history and
 * re-running searches are cheap.
 */
class ChatHistoryRepository(private val context: Context) {

    private val cacheLock = Any()
    @Volatile private var fileIndex: List<FileEntry>? = null
    private val metaCache = ConcurrentHashMap<String, ChatHistoryMeta>()
    private val searchCache = ConcurrentHashMap<String, SearchDoc>()
    private val toolOutputs = ToolOutputStash(context)

    fun hasRoot(): Boolean = FtwRoot.dir(context) != null

    /** Persist (create or overwrite) a chat. Failures are swallowed (logged). */
    suspend fun save(record: ChatHistoryRecord): Boolean = withContext(Dispatchers.IO) {
        try {
            val dir = aiDirForWrite() ?: return@withContext false
            val name = "${record.id}.json"
            val file = dir.findFile(name)?.takeIf { it.isFile }
                ?: FtwRoot.createFile(dir, "application/json", name)
                ?: return@withContext false
            val json = record.toJson()
            // Raw tool outputs stay off the (possibly synced) root (C20).
            val outputs = toolOutputs.strip(json.getJSONArray("transcript"))
            context.contentResolver.openOutputStream(file.uri, "wt")?.use {
                it.write(json.toString().toByteArray())
            } ?: return@withContext false
            toolOutputs.put(record.id, outputs)
            // Refresh caches: the row metadata and search text are known from the
            // record itself; drop the file index so the next open re-orders by the
            // new modification time.
            synchronized(cacheLock) { fileIndex = null }
            val doc = record.toSearchDoc()
            metaCache[record.id] = doc.meta()
            searchCache[record.id] = doc
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to save chat ${record.id}", t)
            false
        }
    }

    /** Recency-ordered metadata slice `[offset, offset + limit)`, newest first. */
    suspend fun loadPage(offset: Int, limit: Int): ChatHistoryPage = withContext(Dispatchers.IO) {
        val index = index()
        val slice = index.drop(offset).take(limit)
        val items = slice.mapNotNull { entry ->
            metaCache[entry.id]
                ?: (searchCache[entry.id] ?: buildSearchDoc(entry)?.also { searchCache[entry.id] = it })
                    ?.meta()?.also { metaCache[it.id] = it }
        }
        ChatHistoryPage(items = items, total = index.size)
    }

    /**
     * Case-insensitive substring search over `title` + user/assistant message
     * text across ALL chats on disk. Tool calls/results/raw items are never
     * searched. Results ordered by `updatedAt` desc; a match outside the title
     * shows as the row's preview.
     */
    suspend fun search(query: String): List<ChatHistoryMeta> = withContext(Dispatchers.IO) {
        val needle = query.trim()
        if (needle.isBlank()) return@withContext emptyList()
        index().mapNotNull { entry ->
            val doc = searchCache[entry.id] ?: buildSearchDoc(entry)?.also { searchCache[entry.id] = it }
            when {
                doc == null -> null
                doc.title.contains(needle, ignoreCase = true) -> doc.meta()
                else -> searchExcerpt(doc.body, needle)?.let { (text, match) ->
                    doc.meta().copy(preview = text, match = match)
                }
            }
        }.sortedByDescending { it.updatedAt }
    }

    /** Read and fully parse a single chat for resume. */
    suspend fun load(id: String): ChatHistoryRecord? = withContext(Dispatchers.IO) {
        try {
            val dir = aiDirForRead() ?: return@withContext null
            val file = dir.findFile("$id.json")?.takeIf { it.isFile } ?: return@withContext null
            val json = readText(file.uri)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return@withContext null
            json.optJSONArray("transcript")?.let { toolOutputs.restore(id, it) }
            parseRecord(json.toString())
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to load chat $id", t)
            null
        }
    }

    /** Removes a chat's file. False when it was not found or could not be deleted. */
    suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val dir = aiDirForRead() ?: return@withContext false
            val file = dir.findFile("$id.json")?.takeIf { it.isFile } ?: return@withContext false
            if (!file.delete()) return@withContext false
            toolOutputs.delete(id)
            synchronized(cacheLock) { fileIndex = null }
            metaCache.remove(id)
            searchCache.remove(id)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to delete chat $id", t)
            false
        }
    }

    /** Deletes every saved chat (C46); returns how many went. */
    suspend fun deleteAll(): Int = withContext(Dispatchers.IO) {
        val files = aiDirForRead()?.listFiles().orEmpty().filter { it.isFile && it.name?.endsWith(".json") == true }
        val deleted = files.count { file ->
            runCatching { file.delete() }.getOrDefault(false)
                .also { gone -> if (gone) toolOutputs.delete(file.name.orEmpty().removeSuffix(".json")) }
        }
        synchronized(cacheLock) { fileIndex = null }
        metaCache.clear()
        searchCache.clear()
        deleted
    }

    /** How many chats are saved. */
    suspend fun count(): Int = withContext(Dispatchers.IO) { index().size }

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
            fileIndex ?: listFilesSorted().also { fileIndex = it }
        }
    }

    /** Single bulk children query → (id, uri, lastModified), newest first. */
    private fun listFilesSorted(): List<FileEntry> {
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
        }.getOrNull() ?: return emptyList()
        val out = mutableListOf<FileEntry>()
        runCatching {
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
        return out.sortedByDescending { it.lastModified }
    }

    private fun buildSearchDoc(entry: FileEntry): SearchDoc? {
        val text = readText(entry.uri) ?: return null
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val said = mutableListOf<Pair<String, String>>()
        json.optJSONArray("messages")?.let { arr ->
            for (i in 0 until arr.length()) {
                val message = arr.optJSONObject(i) ?: continue
                val role = message.optString("role")
                if (role == ROLE_USER || role == ROLE_ASSISTANT) said += role to message.optString("text")
            }
        }
        return searchDoc(
            id = json.optString("id").ifBlank { entry.id },
            title = json.optString("title"),
            updatedAt = json.optLong("updatedAt", entry.lastModified),
            said = said,
        )
    }

    private fun parseRecord(text: String): ChatHistoryRecord? {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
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
                photos = obj.optJSONArray("photos")?.let { a -> List(a.length()) { a.optString(it) }.filter(String::isNotBlank) }.orEmpty(),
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
            earlierSummary = json.optString("earlierSummary").takeIf(String::isNotBlank),
        )
    }

    private fun readText(uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
    }.getOrNull()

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
                        if (message.photos.isNotEmpty()) put("photos", JSONArray(message.photos))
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
            .apply { earlierSummary?.let { put("earlierSummary", it) } }
            .put("transcript", transcriptArr)
            .put("messages", messagesArr)
    }

    private fun ChatHistoryRecord.toSearchDoc(): SearchDoc = searchDoc(
        id = id,
        title = title,
        updatedAt = updatedAt,
        said = messages
            .filter { it.role == ChatGptMessageUi.Role.USER || it.role == ChatGptMessageUi.Role.ASSISTANT }
            .map { it.role.name to it.text },
    )

    /** Messages are searched and previewed as plain one-line text, never markdown. */
    private fun searchDoc(id: String, title: String, updatedAt: Long, said: List<Pair<String, String>>): SearchDoc {
        val lines = said.map { (role, text) -> role to oneLine(markdownPlainText(text)) }
        return SearchDoc(
            id = id,
            title = title.ifBlank { "Untitled chat" },
            updatedAt = updatedAt,
            preview = lines.lastOrNull { it.first == ROLE_ASSISTANT }?.second?.take(PREVIEW_MAX).orEmpty(),
            body = lines.joinToString("  ") { it.second },
        )
    }

    private data class FileEntry(val id: String, val uri: Uri, val lastModified: Long)

    private data class SearchDoc(
        val id: String,
        val title: String,
        val updatedAt: Long,
        val preview: String,
        val body: String,
    ) {
        fun meta() = ChatHistoryMeta(id, title, updatedAt, preview)
    }

    private companion object {
        const val TAG = "ChatHistoryRepo"
        const val DIR_NAME = "ai"
        const val ROLE_USER = "USER"
        const val ROLE_ASSISTANT = "ASSISTANT"
        const val PREVIEW_MAX = 160
    }
}

private fun oneLine(text: String) = text.replace(Regex("\\s+"), " ").trim()

/**
 * About [width] characters of [body] around the first [needle], with "..." where
 * it was cut, and where the match sits in the result. Null when absent.
 */
internal fun searchExcerpt(body: String, needle: String, width: Int = 60): Pair<String, IntRange>? {
    val hit = body.indexOf(needle, ignoreCase = true)
    if (hit < 0) return null
    val start = (hit - width / 3).coerceAtLeast(0)
    val end = (start + width).coerceAtLeast(hit + needle.length).coerceAtMost(body.length)
    val lead = if (start > 0) "..." else ""
    val tail = if (end < body.length) "..." else ""
    val slice = body.substring(start, end)
    val text = lead + slice.trim() + tail
    val at = lead.length + hit - start - (slice.length - slice.trimStart().length)
    return text to (at until at + needle.length)
}

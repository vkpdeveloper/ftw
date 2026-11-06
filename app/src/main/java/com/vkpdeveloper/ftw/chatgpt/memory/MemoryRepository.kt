package com.vkpdeveloper.ftw.chatgpt.memory

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.storage.FtwRoot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.withLock

class MemoryStoreException(val code: String, message: String) : IllegalStateException(message)

/** Owns bounded reads and full-document rewrites of `<FTW Root>/memory.md`. */
class MemoryRepository(context: Context) {
    private val appContext = context.applicationContext

    /**
     * Changes whenever memory.md does: from this app (the counter) or from
     * outside, like a Drive restore or a file editor (the file's time and
     * size, C45). Some providers report time 0; size and the counter still move.
     */
    suspend fun revision(): Long = withContext(Dispatchers.IO) {
        val file = runCatching { FtwRoot.dir(appContext)?.findFile(FILE_NAME) }.getOrNull()
        val stamp = file?.let { 31 * it.lastModified() + it.length() } ?: 0L
        31 * stamp + updates.get()
    }

    /** Empty when Memory is off in What AI can use. */
    suspend fun promptContext(): String = withContext(Dispatchers.IO) {
        if (!AiGate.allows(appContext, AiScope.MEMORY)) return@withContext ""
        try {
            memoryLock.withLock { MemoryDocument.promptContext(readEntries(requireRoot = false)) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            ""
        }
    }

    suspend fun recall(query: String?, limit: Int): List<MemoryEntry> = withContext(Dispatchers.IO) {
        memoryLock.withLock { MemoryDocument.search(readEntries(requireRoot = true), query, limit) }
    }

    suspend fun remember(
        key: String,
        question: String,
        answer: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): MemoryMutation = withContext(Dispatchers.IO) {
        memoryLock.withLock {
            val entries = readEntries(requireRoot = true)
            val mutation = try {
                MemoryDocument.upsert(entries, key, question, answer, nowEpochMs)
            } catch (error: IllegalArgumentException) {
                val code = if (error.message == "Memory limit reached.") "memory_limit_reached" else "invalid_memory"
                throw MemoryStoreException(code, error.message ?: "Invalid memory.")
            }
            writeEntries(mutation.entries)
            mutation
        }
    }

    suspend fun forget(key: String): Boolean = withContext(Dispatchers.IO) {
        memoryLock.withLock {
            val entries = readEntries(requireRoot = true)
            val updated = MemoryDocument.forget(entries, key) ?: return@withLock false
            writeEntries(updated)
            true
        }
    }

    /** Every memory, newest first; empty with no FTW root. For the Memory page (N66). */
    suspend fun all(): List<MemoryEntry> = withContext(Dispatchers.IO) {
        memoryLock.withLock { readEntries(requireRoot = false).sortedByDescending { it.updatedAt } }
    }

    /** Forget everything (Memory page, after a confirm). */
    suspend fun forgetAll() = withContext(Dispatchers.IO) {
        memoryLock.withLock {
            if (readEntries(requireRoot = true).isNotEmpty()) writeEntries(emptyList())
        }
    }

    private fun readEntries(requireRoot: Boolean): List<MemoryEntry> {
        val root = rootDirectory(requireRoot) ?: return emptyList()
        val file = root.findFile(FILE_NAME) ?: return emptyList()
        if (!file.isFile) throw MemoryStoreException("memory_unavailable", "$FILE_NAME is not a file.")
        val bytes = appContext.contentResolver.openInputStream(file.uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_FILE_BYTES) {
                    throw MemoryStoreException("memory_too_large", "$FILE_NAME is larger than 256 KB.")
                }
                output.write(buffer, 0, read)
            }
            output.toString(Charsets.UTF_8.name())
        } ?: throw MemoryStoreException("memory_read_failed", "$FILE_NAME could not be read.")
        return MemoryDocument.parse(bytes)
    }

    private fun writeEntries(entries: List<MemoryEntry>) {
        val root = rootDirectory(requireRoot = true)
            ?: throw MemoryStoreException("root_not_configured", "Set the FTW Root before using memory.")
        if (!root.canWrite()) throw MemoryStoreException("root_not_writable", "The FTW Root is not writable.")
        val file = root.findFile(FILE_NAME)?.also {
            if (!it.isFile) throw MemoryStoreException("memory_unavailable", "$FILE_NAME is not a file.")
        } ?: FtwRoot.createFile(root, MIME_TYPE, FILE_NAME)
            ?: throw MemoryStoreException("memory_write_failed", "$FILE_NAME could not be created.")
        val payload = MemoryDocument.render(entries).toByteArray(Charsets.UTF_8)
        appContext.contentResolver.openOutputStream(file.uri, "wt")?.use { it.write(payload) }
            ?: throw MemoryStoreException("memory_write_failed", "$FILE_NAME could not be written.")
        updates.incrementAndGet()
    }

    private fun rootDirectory(requireRoot: Boolean): DocumentFile? =
        FtwRoot.dir(appContext)
            ?: if (requireRoot) {
                throw MemoryStoreException("root_unavailable", "The FTW Root could not be opened.")
            } else {
                null
            }

    private companion object {
        const val FILE_NAME = "memory.md"
        const val MIME_TYPE = "text/markdown"
        const val MAX_FILE_BYTES = 256 * 1024
        val memoryLock = ReentrantLock()
        val updates = AtomicLong()
    }
}

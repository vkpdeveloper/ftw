package com.vkpdeveloper.ftw.clipboard

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

/**
 * Changes to clipboard history that touch image files. One lock covers
 * storing an image with its row and deleting files no row uses, so a file
 * is never removed between being stored and being recorded.
 */
object ClipboardHistory {
    private const val MAX_ENTRIES = 100
    private val EXPIRY_MS = TimeUnit.DAYS.toMillis(7)
    private val lock = Mutex()

    /**
     * Stores [prepared] and puts its row on top, one row per image. Returns
     * its file name, or null when it already was the newest entry.
     */
    suspend fun addImage(context: Context, prepared: ClipImages.Prepared): String? = lock.withLock {
        val name = ClipImages.keep(context, prepared)
        val dao = ClipboardDatabase.getInstance(context).clipboardDao()
        if (dao.latest()?.image == name) return@withLock null
        val now = System.currentTimeMillis()
        val existing = dao.findImage(name)
        if (existing != null) {
            dao.touch(existing.id, now)
        } else {
            dao.insert(ClipboardEntry(text = "Image ${prepared.width} x ${prepared.height}", timestamp = now, image = name))
        }
        name
    }

    suspend fun delete(context: Context, id: Long) = lock.withLock {
        ClipboardDatabase.getInstance(context).clipboardDao().deleteById(id)
        deleteUnusedFiles(context)
    }

    /** Drops rows older than 7 days or past the newest 100, with their files. */
    suspend fun prune(context: Context) = lock.withLock {
        val dao = ClipboardDatabase.getInstance(context).clipboardDao()
        dao.pruneOlderThan(System.currentTimeMillis() - EXPIRY_MS)
        dao.pruneToCap(MAX_ENTRIES)
        deleteUnusedFiles(context)
    }

    private suspend fun deleteUnusedFiles(context: Context) {
        val used = ClipboardDatabase.getInstance(context).clipboardDao().images().toSet()
        ClipImages.deleteUnused(context, used)
    }
}

package com.vkpdeveloper.ftw.link

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.vkpdeveloper.ftw.clipboard.ClipImages
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Screenshots go to the computer's clipboard, ready to paste.
 *
 * Android tells no app in the background that a screenshot was taken, so
 * while a computer is connected ftw watches MediaStore for a new image in a
 * Screenshots folder, which needs photo access. These go on their own like
 * any copy: only while the phone's Clipboard switch is on, and only to
 * computers sharing their clipboard. The connection notification's "Send
 * screenshot" sends the latest one to every computer on purpose, and a
 * computer that took one with `system.run` gets that one too ([expect]).
 */
object LinkScreenshots {
    /** Only screenshots this new go on their own, so a late or repeated change never sends an old one. */
    private const val FRESH_SECONDS = 20

    private var observer: ContentObserver? = null
    private val sending = Mutex()

    /** MediaStore id of the last screenshot sent on its own; one screenshot fires several changes. */
    private var lastSent = -1L

    /** Computers that asked the phone for a screenshot, until when they still want the next one. */
    private val expecting = ConcurrentHashMap<LinkConnection, Long>()
    private const val EXPECT_MS = 15_000L

    /** [connection] gets the next screenshot as a clipboard image, even while the phone's Clipboard switch is off. */
    fun expect(connection: LinkConnection) {
        expecting[connection] = System.currentTimeMillis() + EXPECT_MS
    }

    @Synchronized
    fun start(context: Context) {
        if (observer != null) return
        val app = context.applicationContext
        val watcher = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                Link.scope.launch { onChanged(app) }
            }
        }
        runCatching { app.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, watcher) }
        observer = watcher
    }

    @Synchronized
    fun stop(context: Context) {
        observer?.let { context.applicationContext.contentResolver.unregisterContentObserver(it) }
        observer = null
        expecting.clear()
    }

    /** Sends the latest screenshot to every connected computer; how many got it, or null when there is none. Blocking. */
    fun sendLatest(context: Context): Int? {
        val uri = latest(context, newerThan = null) ?: return null
        return send(context, uri, Link.readyConnections)
    }

    private suspend fun onChanged(app: Context) = sending.withLock {
        val now = System.currentTimeMillis()
        expecting.entries.removeAll { it.value < now || it.key.closed }
        val asked = expecting.keys.toList()
        val to = (LinkClipboard.sharing() + asked).distinct()
        if (to.isEmpty()) return@withLock
        val since = System.currentTimeMillis() / 1000 - FRESH_SECONDS
        val uri = latest(app, newerThan = since) ?: return@withLock
        val id = ContentUris.parseId(uri)
        if (id == lastSent) return@withLock
        // A screenshot still being written fails to read; a later change retries it.
        if (send(app, uri, to) != null) {
            lastSent = id
            asked.forEach { expecting.remove(it) }
        }
    }

    /** Null when the image could not be read. */
    private fun send(context: Context, uri: Uri, to: List<LinkConnection>): Int? {
        val prepared = ClipImages.prepare(context, uri) ?: return null
        return try {
            LinkClipboard.sendImage(prepared.file, to)
        } finally {
            prepared.file.delete()
        }
    }

    /** The newest image in a Screenshots folder, added after [newerThan] seconds when set. */
    private fun latest(context: Context, newerThan: Long?): Uri? {
        if (!PermissionStatus.isPhotosGranted(context)) return null
        val table = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        // RELATIVE_PATH is Android 10+; before that the file path says where it lives.
        val folder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.MediaColumns.DATA} LIKE ?"
        }
        val selection = buildList {
            add(folder)
            if (newerThan != null) add("${MediaStore.MediaColumns.DATE_ADDED} >= ?")
        }.joinToString(" AND ")
        val args = listOfNotNull("%Screenshots%", newerThan?.toString()).toTypedArray()
        val order = "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC"
        return runCatching {
            context.contentResolver.query(table, arrayOf(MediaStore.MediaColumns._ID), selection, args, order)?.use { cursor ->
                if (cursor.moveToFirst()) ContentUris.withAppendedId(table, cursor.getLong(0)) else null
            }
        }.getOrNull()
    }
}

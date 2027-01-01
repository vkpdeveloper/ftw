package com.vkpdeveloper.ftw.link

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Size
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.clipboard.ClipImages
import com.vkpdeveloper.ftw.clipboard.ClipboardHistory
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors

/** `files` and `photos`: files both ways through Downloads/CalmOS, and the phone's recent photos and videos. */
object LinkFiles {
    private const val CHANNEL = "link_files"
    private const val FOLDER = "CalmOS"
    /** A media file's path: old, but the one place a video's folder shows before Android 10. */
    @Suppress("DEPRECATION")
    private const val DATA_COLUMN = MediaStore.MediaColumns.DATA
    private val senders = Executors.newCachedThreadPool()

    // Computer to phone

    /**
     * A sink for an offered file. Runs on the reader thread; the file is made
     * in Downloads by the first write (or the end, for an empty file), which
     * run on the stream's writer, so MediaStore never holds up the reader. If
     * it cannot be made, the write throws and the stream is cancelled.
     */
    fun receive(context: Context, connection: LinkConnection, offer: JSONObject): LinkStreamSink? {
        if (offer.optBoolean("clip")) return receiveClipImage(context, connection, offer)
        val name = safeName(offer.optString("name"))
        val mime = offer.optString("mime").ifBlank { "application/octet-stream" }
        val digest = MessageDigest.getInstance("SHA-256")
        var target: Pair<Uri, OutputStream>? = null
        fun open(): Pair<Uri, OutputStream> = target ?: create(context, name, mime).also { target = it }
        return object : LinkStreamSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                val output = open().second
                digest.update(bytes, offset, length)
                output.write(bytes, offset, length)
            }

            override fun end(sha256: String?) {
                val (uri, output) = open()
                runCatching { output.close() }
                if (sha256 != null && !sha256.equals(LinkWire.hex(digest.digest()), ignoreCase = true)) {
                    discard(context, uri)
                    return
                }
                finish(context, uri)
                notifySaved(context, uri, name, mime, connection.peerName)
            }

            override fun cancel() {
                val (uri, output) = target ?: return
                runCatching { output.close() }
                discard(context, uri)
            }
        }
    }

    /**
     * `clip: true`: an image for the clipboard, not for Downloads. It is
     * kept in clipboard history and set as the clip, so any app can paste it.
     */
    private fun receiveClipImage(context: Context, connection: LinkConnection, offer: JSONObject): LinkStreamSink? {
        val stream = offer.optInt("stream")
        val temp = runCatching { ClipImages.tempFile(context) }.getOrNull()
        if (temp == null || offer.optLong("size") > ClipImages.MAX_BYTES) {
            temp?.delete()
            connection.send(JSONObject().put("t", "stream.cancel").put("stream", stream))
            return null
        }
        val output = temp.outputStream().buffered()
        val digest = MessageDigest.getInstance("SHA-256")
        var received = 0L
        return object : LinkStreamSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                received += length
                if (received > ClipImages.MAX_BYTES) return
                digest.update(bytes, offset, length)
                output.write(bytes, offset, length)
            }

            override fun end(sha256: String?) {
                runCatching { output.close() }
                val intact = sha256 == null || sha256.equals(LinkWire.hex(digest.digest()), ignoreCase = true)
                if (!intact || received > ClipImages.MAX_BYTES) {
                    temp.delete()
                    return
                }
                Link.scope.launch {
                    val prepared = ClipImages.prepare(context, temp) ?: return@launch
                    ClipboardHistory.addImage(context, prepared)
                    LinkClipboard.setImage(context, prepared.name)
                    ClipboardHistory.prune(context)
                }
            }

            override fun cancel() {
                runCatching { output.close() }
                temp.delete()
            }
        }
    }

    private fun safeName(raw: String): String {
        val name = raw.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[\\u0000-\\u001f:*?\"<>|]"), "_").trim()
        return name.takeIf { it.isNotEmpty() && it != "." && it != ".." }?.take(120) ?: "file"
    }

    /** API 29+: MediaStore Downloads/CalmOS, no permission needed. Older: the app's own Downloads folder. */
    private fun create(context: Context, name: String, mime: String): Pair<Uri, OutputStream> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("No space")
            val out = context.contentResolver.openOutputStream(uri, "w") ?: error("Could not write")
            return uri to out.buffered()
        }
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), FOLDER).apply { mkdirs() }
        var file = File(dir, name)
        var n = 1
        while (file.exists()) file = File(dir, "${name.substringBeforeLast('.')} (${n++})${name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }}")
        return FileProvider.getUriForFile(context, "${context.packageName}.files", file) to file.outputStream().buffered()
    }

    private fun finish(context: Context, uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.authority == MediaStore.AUTHORITY) {
            context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        }
    }

    private fun discard(context: Context, uri: Uri) {
        runCatching { context.contentResolver.delete(uri, null, null) }
    }

    private fun notifySaved(context: Context, uri: Uri, name: String, mime: String, from: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Files from computers", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            context,
            name.hashCode(),
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle(name)
            .setContentText(if (from.isBlank()) "Saved to Downloads" else "From $from, saved to Downloads")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(uri.toString().hashCode(), notification) }
    }

    // Phone to computer

    /** Offers [uri] to every connected computer and streams it in the background. How many got it. */
    fun send(context: Context, uri: Uri): Int {
        val connections = Link.readyConnections
        if (connections.isEmpty()) return 0
        val resolver = context.contentResolver
        var name = "file"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getString(0)?.let { name = it }
                if (!cursor.isNull(1)) size = cursor.getLong(1)
            }
        }
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        connections.forEach { connection ->
            val stream = connection.newStreamId()
            connection.send(
                JSONObject().put("t", "file.offer").put("stream", stream).put("name", name).put("size", size).put("mime", mime),
            )
            senders.execute {
                val input = runCatching { resolver.openInputStream(uri) }.getOrNull()
                if (input == null) connection.cancelStream(stream) else connection.sendStream(stream, input)
            }
        }
        return connections.size
    }

    /** Offers a clipboard image to [connections] and streams it in the background. */
    fun sendClipImage(png: ByteArray, connections: List<LinkConnection>) {
        connections.forEach { connection ->
            val stream = connection.newStreamId()
            connection.send(
                JSONObject().put("t", "file.offer").put("stream", stream).put("name", "Clipboard.png")
                    .put("size", png.size).put("mime", "image/png").put("clip", true),
            )
            senders.execute { connection.sendStream(stream, png.inputStream()) }
        }
    }

    // Photos and videos

    /** Video ids carry this prefix so thumb and get know which MediaStore table to read. */
    const val VIDEO_PREFIX = "video:"

    private fun requirePhotos(context: Context) {
        if (!LinkFeatures.photos(context)) throw LinkError.denied("Photos are off in Settings > Computers")
    }

    /** One row of photos.recent, with the second it was added for ordering. */
    class Media(val added: Long, val json: JSONObject)

    /**
     * Recent photos, and videos too when [videos] is set (the computer says
     * it knows them) and Android lets us read them, newest first.
     */
    fun recent(context: Context, limit: Int, before: Long?, videos: Boolean): JSONObject {
        requirePhotos(context)
        val count = limit.coerceIn(1, 200)
        val photos = queryMedia(context, video = false, count, before)
        val clips = if (videos && PermissionStatus.isVideosGranted(context)) queryMedia(context, video = true, count, before) else emptyList()
        return JSONObject().put("photos", JSONArray(newestFirst(photos, clips, count).map { it.json }))
    }

    /** Both lists come sorted newest first; the merge keeps that and takes [limit]. */
    fun newestFirst(a: List<Media>, b: List<Media>, limit: Int): List<Media> = (a + b).sortedByDescending { it.added }.take(limit)

    private fun queryMedia(context: Context, video: Boolean, limit: Int, before: Long?): List<Media> {
        val table = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val columns = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(if (video) MediaStore.Video.VideoColumns.DATE_TAKEN else MediaStore.Images.ImageColumns.DATE_TAKEN)
            add(MediaStore.MediaColumns.DATE_ADDED)
            add(MediaStore.MediaColumns.WIDTH)
            add(MediaStore.MediaColumns.HEIGHT)
            add(MediaStore.MediaColumns.SIZE)
            if (video) {
                add(MediaStore.Video.VideoColumns.DURATION)
                add(MediaStore.MediaColumns.MIME_TYPE)
                addAll(videoPlaceColumns())
            }
        }.toTypedArray()
        val clauses = mutableListOf<String>()
        val argList = mutableListOf<String>()
        before?.let {
            clauses += "${MediaStore.MediaColumns.DATE_ADDED} < ?"
            argList += (it / 1000).toString()
        }
        // Dev Mode's test recordings stay on the phone until the person shares one, so they aren't listed here.
        if (video && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            clauses += "(${MediaStore.MediaColumns.RELATIVE_PATH} IS NULL OR ${MediaStore.MediaColumns.RELATIVE_PATH} != ?)"
            argList += DevRecordings.RELATIVE_DIR
        }
        val selection = clauses.takeIf { it.isNotEmpty() }?.joinToString(" AND ")
        val args = argList.takeIf { it.isNotEmpty() }?.toTypedArray()
        val rows = mutableListOf<Media>()
        var read = 0
        // A video left out below leaves its batch short, so the next one is read until the page is full or the table ends.
        do {
            val skipped = read
            newestRows(context, table, columns, selection, args, limit, skipped)?.use { cursor ->
                while (cursor.moveToNext() && rows.size < limit) {
                    read++
                    // The same check as a video's number gets, so the list holds only what can be opened.
                    if (video && !runCatching { videoMayBeShared(cursor, 9) }.getOrDefault(false)) continue
                    val added = cursor.getLong(3)
                    val taken = cursor.getLong(2).takeIf { it > 0 } ?: (added * 1000)
                    val json = JSONObject()
                        .put("id", (if (video) VIDEO_PREFIX else "") + cursor.getLong(0))
                        .put("name", cursor.getString(1).orEmpty())
                        .put("time", taken)
                        .put("added", added * 1000)
                        .put("width", cursor.getInt(4))
                        .put("height", cursor.getInt(5))
                        .put("size", cursor.getLong(6))
                    if (video) {
                        json.put("kind", "video").put("duration", cursor.getLong(7))
                        cursor.getString(8)?.let { json.put("mime", it) }
                    }
                    rows += Media(added, json)
                }
            }
        } while (rows.size < limit && read - skipped == limit)
        return rows
    }

    /** At most [limit] rows of [table], newest first, after the first [skip]. */
    private fun newestRows(
        context: Context,
        table: Uri,
        columns: Array<String>,
        selection: String?,
        args: Array<String>?,
        limit: Int,
        skip: Int,
    ): Cursor? {
        val order = "${MediaStore.MediaColumns.DATE_ADDED} DESC"
        // Android 11's MediaStore refuses LIMIT in the sort order and takes it as an argument instead.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return context.contentResolver.query(table, columns, selection, args, "$order LIMIT $skip, $limit")
        }
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order)
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
            putInt(ContentResolver.QUERY_ARG_OFFSET, skip)
        }
        return context.contentResolver.query(table, columns, query, null)
    }

    /** The content uri for a photos.recent id, and whether it is a video. */
    private fun mediaUri(context: Context, id: String): Pair<Uri, Boolean> {
        val video = id.startsWith(VIDEO_PREFIX)
        val number = id.removePrefix(VIDEO_PREFIX).toLongOrNull() ?: throw LinkError.notFound()
        if (video && !PermissionStatus.isVideosGranted(context)) throw LinkError.denied("Videos are not allowed for CalmOS")
        val table = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = ContentUris.withAppendedId(table, number)
        // A test recording isn't in the list, and isn't served by its number either.
        // A video whose folder can't be read is refused too.
        if (video && !videoMayBeShared(context, uri)) throw LinkError.notFound("That video is gone")
        return uri to video
    }

    /** Where a video lives, read from MediaStore, passes [DevRecordRules.mayShareVideo]. False when it can't be read. */
    private fun videoMayBeShared(context: Context, uri: Uri): Boolean = runCatching {
        val columns = videoPlaceColumns()
        context.contentResolver.query(uri, columns, null, null, null)?.use {
            if (!it.moveToFirst()) return@use false
            videoMayBeShared(it, 0)
        } ?: false
    }.getOrDefault(false)

    /** RELATIVE_PATH (Android 10+) and the file path, in that order. */
    private fun videoPlaceColumns(): Array<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(MediaStore.MediaColumns.RELATIVE_PATH)
        add(DATA_COLUMN)
    }.toTypedArray()

    /** [videoPlaceColumns] read from [cursor], starting at column [first]. */
    private fun videoMayBeShared(cursor: Cursor, first: Int): Boolean {
        val relative = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) cursor.getString(first) else null
        val data = cursor.getString(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) first + 1 else first)
        return DevRecordRules.mayShareVideo(relative, data)
    }

    fun thumb(context: Context, id: String): JSONObject {
        requirePhotos(context)
        val (uri, video) = mediaUri(context, id)
        val bitmap = runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> context.contentResolver.loadThumbnail(uri, Size(256, 256), null)
                video -> @Suppress("DEPRECATION") MediaStore.Video.Thumbnails.getThumbnail(
                    context.contentResolver,
                    ContentUris.parseId(uri),
                    MediaStore.Video.Thumbnails.MINI_KIND,
                    null,
                )
                else -> {
                    val options = BitmapFactory.Options().apply { inSampleSize = 8 }
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                }
            }
        }.getOrNull() ?: throw LinkError.notFound("That photo is gone")
        return JSONObject().put("data", LinkMedia.encodeJpeg(bitmap, 256))
    }

    /**
     * Replies with the stream id, then streams the original. With [offset]
     * and [length] only those bytes go, so a computer can play a video while
     * it streams and jump around in it; `size` stays the whole file's.
     */
    fun get(context: Context, connection: LinkConnection, requestId: Int, id: String, offset: Long, length: Long?) {
        requirePhotos(context)
        val (uri, video) = mediaUri(context, id)
        val gone = if (video) "That video is gone" else "That photo is gone"
        val resolver = context.contentResolver
        var name = if (video) "video.mp4" else "photo.jpg"
        var size = -1L
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE), null, null, null)?.use {
            if (!it.moveToFirst()) throw LinkError.notFound(gone)
            name = it.getString(0) ?: name
            size = it.getLong(1)
        } ?: throw LinkError.notFound(gone)
        val range = byteRange(offset, length, size)
        val input = runCatching { resolver.openInputStream(uri) }.getOrNull() ?: throw LinkError.notFound(gone)
        val stream = connection.newStreamId()
        connection.openStream(stream)
        val reply = JSONObject().put("stream", stream).put("name", name).put("size", size)
            .put("mime", resolver.getType(uri) ?: if (video) "video/mp4" else "image/jpeg")
        if (range != null) reply.put("offset", range.first).put("length", range.last - range.first + 1)
        connection.reply(requestId, reply)
        senders.execute {
            val body = if (range == null) input else runCatching { RangeInputStream(input, range.first, range.last - range.first + 1) }.getOrNull()
            if (body == null) connection.cancelStream(stream) else connection.sendStream(stream, body)
        }
    }

    /** The bytes a ranged photos.get or files.get covers, clamped to the file; null for the whole file. */
    fun byteRange(offset: Long, length: Long?, size: Long): LongRange? {
        if (offset <= 0 && length == null) return null
        if (size < 0) throw LinkError.failed("Size unknown")
        if (offset >= size) throw LinkError.failed("Past the end")
        val start = offset.coerceAtLeast(0)
        val count = if (length == null || length <= 0) size - start else minOf(length, size - start)
        return start until start + count
    }

    /** [length] bytes of [source] from [offset]. MediaStore files seek; anything else skips. */
    class RangeInputStream(private val source: InputStream, offset: Long, private var left: Long) : InputStream() {
        init {
            if (source is FileInputStream) {
                source.channel.position(offset)
            } else {
                var skipped = 0L
                while (skipped < offset) {
                    val step = source.skip(offset - skipped)
                    if (step <= 0) {
                        if (source.read() < 0) break
                        skipped++
                    } else {
                        skipped += step
                    }
                }
            }
        }

        override fun read(): Int {
            if (left <= 0) return -1
            return source.read().also { if (it >= 0) left-- }
        }

        override fun read(buffer: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val read = source.read(buffer, off, minOf(len.toLong(), left).toInt())
            if (read > 0) left -= read
            return read
        }

        override fun close() = source.close()
    }
}

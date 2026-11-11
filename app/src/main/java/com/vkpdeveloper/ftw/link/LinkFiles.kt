package com.vkpdeveloper.ftw.link

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Size
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.clipboard.ClipImages
import com.vkpdeveloper.ftw.clipboard.ClipboardHistory
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors

/** `files` and `photos`: files both ways through Downloads/CalmOS, and the phone's recent photos. */
object LinkFiles {
    private const val CHANNEL = "link_files"
    private const val FOLDER = "CalmOS"
    private val senders = Executors.newCachedThreadPool()

    // Computer to phone

    /** A sink for an offered file, or null after replying why not. Runs on the reader thread. */
    fun receive(context: Context, connection: LinkConnection, offer: JSONObject): LinkStreamSink? {
        if (offer.optBoolean("clip")) return receiveClipImage(context, connection, offer)
        val stream = offer.optInt("stream")
        val name = safeName(offer.optString("name"))
        val mime = offer.optString("mime").ifBlank { "application/octet-stream" }
        val target = runCatching { create(context, name, mime) }.getOrNull()
        if (target == null) {
            connection.send(JSONObject().put("t", "stream.cancel").put("stream", stream))
            return null
        }
        val (uri, output) = target
        val digest = MessageDigest.getInstance("SHA-256")
        return object : LinkStreamSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                digest.update(bytes, offset, length)
                output.write(bytes, offset, length)
            }

            override fun end(sha256: String?) {
                runCatching { output.close() }
                if (sha256 != null && !sha256.equals(LinkWire.hex(digest.digest()), ignoreCase = true)) {
                    discard(context, uri)
                    return
                }
                finish(context, uri)
                notifySaved(context, uri, name, mime, connection.peerName)
            }

            override fun cancel() {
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

    // Photos

    private fun requirePhotos(context: Context) {
        if (!LinkFeatures.photos(context)) throw LinkError.denied("Photos are off in Settings > Computers")
    }

    fun recent(context: Context, limit: Int, before: Long?): JSONObject {
        requirePhotos(context)
        val columns = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.SIZE,
        )
        val selection = before?.let { "${MediaStore.Images.Media.DATE_ADDED} < ?" }
        val args = before?.let { arrayOf((it / 1000).toString()) }
        val photos = JSONArray()
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            columns,
            selection,
            args,
            "${MediaStore.Images.Media.DATE_ADDED} DESC",
        )?.use { cursor ->
            while (cursor.moveToNext() && photos.length() < limit.coerceIn(1, 200)) {
                val taken = cursor.getLong(2).takeIf { it > 0 } ?: (cursor.getLong(3) * 1000)
                photos.put(
                    JSONObject()
                        .put("id", cursor.getLong(0).toString())
                        .put("name", cursor.getString(1).orEmpty())
                        .put("time", taken)
                        .put("added", cursor.getLong(3) * 1000)
                        .put("width", cursor.getInt(4))
                        .put("height", cursor.getInt(5))
                        .put("size", cursor.getLong(6)),
                )
            }
        }
        return JSONObject().put("photos", photos)
    }

    private fun photoUri(id: String): Uri =
        ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toLongOrNull() ?: throw LinkError.notFound())

    fun thumb(context: Context, id: String): JSONObject {
        requirePhotos(context)
        val uri = photoUri(id)
        val bitmap = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(uri, Size(256, 256), null)
            } else {
                val options = BitmapFactory.Options().apply { inSampleSize = 8 }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            }
        }.getOrNull() ?: throw LinkError.notFound("That photo is gone")
        return JSONObject().put("data", LinkMedia.encodeJpeg(bitmap, 256))
    }

    /** Replies with the stream id, then streams the original. */
    fun get(context: Context, connection: LinkConnection, requestId: Int, id: String) {
        requirePhotos(context)
        val uri = photoUri(id)
        val resolver = context.contentResolver
        var name = "photo.jpg"
        var size = -1L
        resolver.query(uri, arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.SIZE), null, null, null)?.use {
            if (!it.moveToFirst()) throw LinkError.notFound("That photo is gone")
            name = it.getString(0) ?: name
            size = it.getLong(1)
        } ?: throw LinkError.notFound("That photo is gone")
        val input = runCatching { resolver.openInputStream(uri) }.getOrNull() ?: throw LinkError.notFound("That photo is gone")
        val stream = connection.newStreamId()
        connection.openStream(stream)
        connection.reply(
            requestId,
            JSONObject().put("stream", stream).put("name", name).put("size", size).put("mime", resolver.getType(uri) ?: "image/jpeg"),
        )
        senders.execute { connection.sendStream(stream, input) }
    }
}

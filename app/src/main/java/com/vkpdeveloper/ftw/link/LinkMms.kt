package com.vkpdeveloper.ftw.link

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.link.sms.IMmsLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * `mms`: picture and group texts through CalmOS Link. Reading them rides on
 * `sms.threads` and `sms.messages` (Link adds the MMS fields); this adds
 * their pictures (`sms.thumb`, `sms.part`) and sending (`mms.send`). The
 * phone shrinks pictures from the computer to fit the carrier's MMS limit.
 */
object LinkMms {
    private const val TAG = "LinkMms"
    private const val ACTION = "com.vkpdeveloper.ftw.link.MMS"
    private const val MAX_FILES = 10
    private const val MAX_UPLOAD_BYTES = 25L * 1024 * 1024
    private const val MAX_PART_BYTES = 8 * 1024 * 1024
    /** Room for the MMS headers, the layout part and the words. */
    private const val OVERHEAD = 6 * 1024

    @Volatile private var remote: IMmsLink? = null
    @Volatile private var ready = false
    private var connection: ServiceConnection? = null

    fun ready(): Boolean = remote != null && ready

    @Synchronized
    fun bind(context: Context) {
        if (connection != null) return
        val appContext = context.applicationContext
        if (!LinkSms.installed(appContext)) return
        val next = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val link = IMmsLink.Stub.asInterface(binder)
                remote = link
                ready = runCatching { link.ready() }.getOrDefault(false)
                Link.featuresChanged()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                remote = null
                ready = false
                Link.featuresChanged()
            }

            override fun onBindingDied(name: ComponentName) {
                unbind(appContext)
                bind(appContext)
            }
        }
        // An older Link has no MMS service: texts stay plain and there is no `mms` feature.
        val intent = Intent(ACTION).setPackage(BuildConfig.LINK_PACKAGE)
        val bound = runCatching { appContext.bindService(intent, next, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (bound) connection = next else runCatching { appContext.unbindService(next) }
    }

    @Synchronized
    fun unbind(context: Context) {
        val current = connection ?: return
        connection = null
        runCatching { context.applicationContext.unbindService(current) }
        remote = null
        ready = false
    }

    /** Link's texts switch is the MMS one too, so its change (seen by LinkSms) is re-read here. */
    fun refreshReady() {
        val now = runCatching { remote?.ready() }.getOrNull() ?: false
        if (now != ready) {
            ready = now
            Link.featuresChanged()
        }
    }

    private fun link(): IMmsLink =
        remote ?: throw LinkError.unsupported("Update CalmOS Link on the phone for picture texts")

    private fun parse(text: String): JSONObject {
        val json = JSONObject(text)
        json.optJSONObject("error")?.let { throw LinkError(it.optString("code", "failed"), it.optString("msg")) }
        return json
    }

    /** Contact names for a group thread's people (`names`, in `addresses` order) and an MMS sender (`name`). */
    fun withNames(context: Context, json: JSONObject) {
        val addresses = json.optJSONArray("addresses")
        if (addresses != null) {
            val names = JSONArray()
            for (i in 0 until addresses.length()) names.put(LinkSms.nameFor(context, addresses.optString(i)).orEmpty())
            json.put("names", names)
        }
        if (json.optBoolean("mms") && !json.has("name")) {
            LinkSms.nameFor(context, json.optString("address"))?.let { json.put("name", it) }
        }
    }

    private fun partId(text: String): Long = text.toLongOrNull()?.takeIf { it > 0 } ?: throw LinkError.notFound("That picture is gone")

    private fun readPart(partId: Long): Pair<JSONObject, ByteArray> {
        val info = parse(link().partInfo(partId))
        val pipe = link().part(partId) ?: throw LinkError.notFound("That picture is gone")
        val bytes = ParcelFileDescriptor.AutoCloseInputStream(pipe).use { readCapped(it, MAX_PART_BYTES) }
        return info to bytes
    }

    private fun readCapped(input: InputStream, cap: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
            if (out.size() > cap) throw LinkError.failed("That attachment is too big")
        }
        return out.toByteArray()
    }

    /** `sms.thumb`: a picture from an MMS, as a small JPEG. */
    fun thumb(partIdText: String): JSONObject {
        val (info, bytes) = readPart(partId(partIdText))
        if (!info.optString("mime").startsWith("image/")) throw LinkError.notFound("That is not a picture")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 400) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw LinkError.failed("Couldn't open that picture")
        return JSONObject()
            .put("data", LinkMedia.encodeJpeg(bitmap, 400, quality = 75))
            .put("w", bounds.outWidth)
            .put("h", bounds.outHeight)
    }

    /** `sms.part`: replies with the stream id, then streams the attachment as the phone stored it. */
    fun part(connection: LinkConnection, requestId: Int, partIdText: String) {
        val (info, bytes) = readPart(partId(partIdText))
        val stream = connection.newStreamId()
        connection.openStream(stream)
        connection.reply(
            requestId,
            JSONObject()
                .put("stream", stream)
                .put("size", bytes.size)
                .put("mime", info.optString("mime", "application/octet-stream"))
                .put("name", info.optString("name").ifBlank { defaultName(info.optString("mime")) }),
        )
        Link.scope.launch { connection.sendStream(stream, bytes.inputStream()) }
    }

    private fun defaultName(mime: String): String {
        val ext = when {
            mime == "image/jpeg" || mime == "image/jpg" -> "jpg"
            mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/") -> mime.substringAfter('/').substringBefore(';').take(5)
            mime.contains("vcard") -> "vcf"
            else -> "bin"
        }
        return "attachment.$ext"
    }

    // Sending

    private class Upload(val name: String, val mime: String, val file: File) {
        val done = CompletableDeferred<Boolean>()
        fun discard() {
            done.complete(false)
            file.delete()
        }
    }

    /**
     * `mms.send`: a group text, or a text with pictures. The computer streams
     * each attachment right after the request, as with `chats.send`.
     */
    fun send(context: Context, connection: LinkConnection, id: Int, message: JSONObject) {
        val app = context.applicationContext
        // On the reader thread, so the sinks exist before the computer's chunks arrive.
        val uploads = try {
            acceptUploads(app, connection, message.optJSONArray("attachments"))
        } catch (e: Exception) {
            connection.replyError(id, e as? LinkError ?: LinkError.failed("Couldn't take those files. Try again."))
            return
        }
        Link.scope.launch {
            try {
                val list = message.optJSONArray("addresses")
                val addresses = (0 until (list?.length() ?: 0)).map { list!!.optString(it).trim() }.filter { it.isNotEmpty() }.distinct()
                if (addresses.isEmpty()) throw LinkError.failed("Add someone to send to")
                val body = message.optString("body").trim()
                if (body.isEmpty() && uploads.isEmpty()) throw LinkError.failed("Add words or a picture")
                val link = link()
                val arrived = withTimeout(5 * 60_000) { uploads.map { it.done }.awaitAll() }
                uploads.forEachIndexed { i, upload -> if (!arrived[i]) throw LinkError.failed("${upload.name} didn't arrive. Try again.") }
                val budget = runCatching { link.maxSize() }.getOrDefault(300 * 1024) - OVERHEAD - body.toByteArray().size
                val parts = fit(uploads, budget)
                val request = JSONObject().put("addresses", JSONArray(addresses)).put("body", body)
                val specs = JSONArray()
                parts.forEach { specs.put(JSONObject().put("mime", it.mime).put("name", it.name).put("size", it.bytes.size)) }
                request.put("parts", specs)
                val result = if (parts.isEmpty()) {
                    link.send(request.toString(), null)
                } else {
                    val (read, write) = ParcelFileDescriptor.createPipe()
                    val writer = Thread {
                        runCatching {
                            ParcelFileDescriptor.AutoCloseOutputStream(write).use { out -> parts.forEach { out.write(it.bytes) } }
                        }
                    }.apply { name = "mms-send" }
                    writer.start()
                    try {
                        link.send(request.toString(), read)
                    } finally {
                        runCatching { read.close() }
                    }
                }
                parse(result)
                connection.reply(id, JSONObject())
            } catch (e: LinkError) {
                connection.replyError(id, e)
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                connection.replyError(id, LinkError.failed("The pictures took too long to arrive"))
            } catch (e: Exception) {
                Log.w(TAG, "mms.send failed", e)
                connection.replyError(id, LinkError.failed(e.message?.take(180) ?: "The phone could not send that"))
            } finally {
                uploads.forEach { it.discard() }
            }
        }
    }

    private fun acceptUploads(context: Context, connection: LinkConnection, offers: JSONArray?): List<Upload> {
        if (offers == null) return emptyList()
        if (offers.length() > MAX_FILES) throw LinkError.failed("Up to $MAX_FILES pictures in a text")
        val dir = File(context.cacheDir, "link_mms_uploads").apply { mkdirs() }
        return (0 until offers.length()).map { index ->
            val offer = offers.getJSONObject(index)
            val upload = Upload(
                offer.optString("name").substringAfterLast('/').substringAfterLast('\\').ifBlank { "Picture" }.take(120),
                offer.optString("mime").lowercase(),
                File.createTempFile("mms", null, dir),
            )
            val output = upload.file.outputStream()
            val digest = MessageDigest.getInstance("SHA-256")
            var received = 0L
            connection.acceptStream(
                offer.optInt("stream"),
                object : LinkStreamSink {
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        received += length
                        if (received > MAX_UPLOAD_BYTES) return
                        digest.update(bytes, offset, length)
                        output.write(bytes, offset, length)
                    }

                    override fun end(sha256: String?) {
                        runCatching { output.close() }
                        val intact = sha256 == null || sha256.equals(LinkWire.hex(digest.digest()), ignoreCase = true)
                        upload.done.complete(intact && received <= MAX_UPLOAD_BYTES)
                    }

                    override fun cancel() {
                        runCatching { output.close() }
                        upload.done.complete(false)
                    }
                },
            )
            upload
        }
    }

    class Prepared(val mime: String, val name: String, val bytes: ByteArray)

    /**
     * Each attachment as it will go out: pictures shrunk to a JPEG that fits
     * their share of [budget]; other files as they are, if they fit at all.
     */
    private fun fit(uploads: List<Upload>, budget: Int): List<Prepared> {
        if (uploads.isEmpty()) return emptyList()
        if (budget <= 8 * 1024) throw LinkError.failed("Too many words for a picture text")
        val others = uploads.filterNot { isImage(it) }
        val prepared = HashMap<Upload, Prepared>()
        var left = budget
        others.forEach {
            val size = it.file.length()
            if (size > left) throw LinkError.failed("${it.name} is too big for a picture text")
            left -= size.toInt()
            prepared[it] = Prepared(it.mime.ifBlank { "application/octet-stream" }, it.name, it.file.readBytes())
        }
        val images = uploads.filter { isImage(it) }
        if (images.isNotEmpty()) {
            val share = left / images.size
            if (share < 8 * 1024) throw LinkError.failed("Too many pictures for one text")
            images.forEach { prepared[it] = shrink(it, share) }
        }
        return uploads.map { prepared.getValue(it) }
    }

    private fun isImage(upload: Upload): Boolean {
        if (upload.mime.startsWith("image/")) return true
        val ext = upload.name.substringAfterLast('.', "").lowercase()
        return ext in setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp")
    }

    private fun shrink(upload: Upload, target: Int): Prepared {
        val size = upload.file.length()
        val sendable = upload.mime in setOf("image/jpeg", "image/png", "image/gif")
        // A GIF that fits keeps its animation; anything that fits and phones can show goes as it is.
        if (sendable && size <= target) return Prepared(upload.mime, upload.name, upload.file.readBytes())
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(upload.file.path, bounds)
        if (bounds.outWidth <= 0) throw LinkError.failed("Couldn't open ${upload.name}")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
        val decoded = BitmapFactory.decodeFile(upload.file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw LinkError.failed("Couldn't open ${upload.name}")
        val bitmap = upright(decoded, upload.file)
        val base = upload.name.substringBeforeLast('.').ifBlank { "Picture" }
        for (side in intArrayOf(1600, 1280, 1024, 800, 640, 480, 360)) {
            val scaled = scaled(bitmap, side)
            for (quality in intArrayOf(85, 75, 65, 55)) {
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (out.size() <= target) return Prepared("image/jpeg", "$base.jpg", out.toByteArray())
            }
        }
        throw LinkError.failed("Couldn't make ${upload.name} small enough to text")
    }

    private fun scaled(bitmap: Bitmap, longSide: Int): Bitmap {
        val scale = longSide.toFloat() / maxOf(bitmap.width, bitmap.height)
        if (scale >= 1f) return bitmap
        return Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true)
    }

    /** Photos from a camera carry their turn in EXIF; the re-encoded JPEG would lose it. */
    private fun upright(bitmap: Bitmap, file: File): Bitmap {
        val orientation = runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) }.getOrDefault(0)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}

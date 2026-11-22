package com.vkpdeveloper.ftw.chatgpt.attachments

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Attachments live in app storage (`files/chat_attachments/<id>`), not in the
 * FTW root: chat files there may sync, and base64 photos would bloat them. A
 * saved chat only names the id; a chat restored where the file is missing
 * shows the attachment as gone and tells the model so ([ChatAttachments.inline]).
 */
class ChatAttachmentStore(context: Context) {
    private val app = context.applicationContext
    private val dir = File(app.filesDir, DIR)

    sealed interface ImportResult {
        data class Imported(val attachment: ChatAttachment) : ImportResult
        data class Rejected(val message: String) : ImportResult
    }

    fun file(id: String): File = File(dir, id)

    /**
     * Copies a picked photo or file in. Photos are downscaled to
     * [ChatAttachments.IMAGE_MAX_SIDE] and re-encoded as JPEG (EXIF rotation
     * applied); files are copied as they are, up to [ChatAttachments.MAX_FILE_BYTES].
     * [onProgress] gets 0..1 while a file copies.
     */
    suspend fun import(
        uri: Uri,
        // A file that came from a computer has no provider to describe it, so its name and type ride along.
        knownName: String? = null,
        knownType: String? = null,
        onProgress: (Float) -> Unit = {},
    ): ImportResult = withContext(Dispatchers.IO) {
        val (displayName, reportedSize) = describe(uri)
        val name = knownName ?: displayName ?: "File"
        val mime = knownType ?: app.contentResolver.getType(uri)
        try {
            if (ChatAttachments.isImage(mime)) {
                importImage(uri, name)
            } else {
                val ext = ChatAttachments.fileExtension(mime, name)
                    ?: return@withContext ImportResult.Rejected("Can't attach $name. Photos, PDFs and text files work.")
                if (reportedSize != null && reportedSize > ChatAttachments.MAX_FILE_BYTES) {
                    return@withContext ImportResult.Rejected(tooBig(name))
                }
                importFile(uri, name, ext, reportedSize, onProgress)
            }
        } catch (error: Throwable) {
            Log.w(TAG, "Failed to import attachment", error)
            ImportResult.Rejected("Couldn't open $name")
        }
    }

    fun delete(ids: Collection<String>) {
        ids.filter(ChatAttachments::isValidId).forEach { file(it).delete() }
    }

    /** The bytes as a data URL for the request, or null when the file is gone. */
    fun dataUrl(id: String): String? {
        if (!ChatAttachments.isValidId(id)) return null
        val file = file(id).takeIf { it.isFile } ?: return null
        return "data:${ChatAttachments.mimeForId(id)};base64," + Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
    }

    /**
     * The send window with every attachment reference replaced by its bytes.
     * Items without attachments pass through untouched, so a chat with none
     * sends exactly what it always did.
     */
    suspend fun inline(items: List<CodexInputItem>): List<CodexInputItem> = withContext(Dispatchers.IO) {
        items.map { item ->
            when {
                item is CodexInputItem.Message && item.attachments.isNotEmpty() ->
                    CodexInputItem.Raw(ChatAttachments.inline(item.toJson(), ::dataUrl).toString())
                item is CodexInputItem.Raw && ChatAttachments.hasRefs(item.json) ->
                    CodexInputItem.Raw(ChatAttachments.inline(JSONObject(item.json), ::dataUrl).toString())
                else -> item
            }
        }
    }

    private fun importImage(uri: Uri, name: String): ImportResult {
        val bitmap = decodeImage(uri) ?: return ImportResult.Rejected("Couldn't open $name")
        // JPEG has no transparency; a clear background would turn black.
        val opaque = if (bitmap.hasAlpha()) {
            Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also {
                Canvas(it).apply {
                    drawColor(Color.WHITE)
                    drawBitmap(bitmap, 0f, 0f, null)
                }
            }
        } else {
            bitmap
        }
        val id = "${UUID.randomUUID()}.jpg"
        dir.mkdirs()
        file(id).outputStream().use { opaque.compress(Bitmap.CompressFormat.JPEG, ChatAttachments.JPEG_QUALITY, it) }
        val attachment = ChatAttachment(
            id = id,
            kind = ChatAttachment.Kind.IMAGE,
            name = name,
            sizeBytes = file(id).length(),
            width = opaque.width,
            height = opaque.height,
        )
        if (opaque !== bitmap) opaque.recycle()
        bitmap.recycle()
        return ImportResult.Imported(attachment)
    }

    private fun importFile(uri: Uri, name: String, ext: String, size: Long?, onProgress: (Float) -> Unit): ImportResult {
        val id = "${UUID.randomUUID()}.$ext"
        dir.mkdirs()
        val target = file(id)
        var copied = 0L
        val input = app.contentResolver.openInputStream(uri) ?: return ImportResult.Rejected("Couldn't open $name")
        try {
            input.use { source ->
                target.outputStream().use { sink ->
                    val buffer = ByteArray(COPY_BUFFER)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        copied += read
                        // Some providers report no size; the limit still holds.
                        if (copied > ChatAttachments.MAX_FILE_BYTES) throw TooBig()
                        sink.write(buffer, 0, read)
                        if (size != null && size > 0) onProgress((copied.toFloat() / size).coerceAtMost(1f))
                    }
                }
            }
        } catch (error: TooBig) {
            target.delete()
            return ImportResult.Rejected(tooBig(name))
        } catch (error: IOException) {
            target.delete()
            throw error
        }
        if (copied == 0L) {
            target.delete()
            return ImportResult.Rejected("$name is empty")
        }
        return ImportResult.Imported(ChatAttachment(id, ChatAttachment.Kind.FILE, name, copied))
    }

    private fun decodeImage(uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ImageDecoder applies EXIF rotation and decodes HEIC.
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = ChatAttachments.IMAGE_MAX_SIDE.toFloat() / max(info.size.width, info.size.height)
                if (scale < 1f) {
                    decoder.setTargetSize(
                        (info.size.width * scale).roundToInt().coerceAtLeast(1),
                        (info.size.height * scale).roundToInt().coerceAtLeast(1),
                    )
                }
            }
        }
        val resolver = app.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longest = max(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        var sample = 1
        while (longest / (sample * 2) >= ChatAttachments.IMAGE_MAX_SIDE) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val scale = ChatAttachments.IMAGE_MAX_SIDE.toFloat() / max(decoded.width, decoded.height)
        val matrix = Matrix()
        if (scale < 1f) matrix.postScale(scale, scale)
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) }
        }.getOrNull() ?: 0
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        }
        if (matrix.isIdentity) return decoded
        return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            .also { if (it !== decoded) decoded.recycle() }
    }

    private fun describe(uri: Uri): Pair<String?, Long?> = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null to null
                val name = cursor.getString(0)?.takeIf(String::isNotBlank)
                val size = if (cursor.isNull(1)) null else cursor.getLong(1).takeIf { it > 0 }
                name to size
            }
    }.getOrNull() ?: (uri.lastPathSegment to null)

    private class TooBig : IOException()

    private fun tooBig(name: String) = "$name is over ${ChatAttachments.MAX_FILE_BYTES / (1024 * 1024)} MB"

    companion object {
        private const val TAG = "ChatAttachments"
        private const val DIR = "chat_attachments"
        private const val COPY_BUFFER = 64 * 1024
    }
}

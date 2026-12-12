package com.vkpdeveloper.ftw.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Copied images on disk. Each one is a PNG or JPEG in filesDir/clipboard
 * named by its SHA-256, with a small PNG thumbnail beside it, and reaches
 * other apps through the FileProvider so it can go back on the clipboard.
 */
object ClipImages {
    /** Longest side kept; bigger images are scaled down. */
    const val MAX_EDGE = 4096

    /** Bigger sources are not read at all. */
    const val MAX_BYTES = 40L * 1024 * 1024

    private const val THUMB_EDGE = 128
    private const val FOLDER = "clipboard"
    private const val THUMB_SUFFIX = ".thumb.png"
    private const val JPEG_QUALITY = 90
    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)

    /** A PNG or JPEG ready to keep or send, not yet in the store. */
    class Prepared(val file: File, val name: String, val width: Int, val height: Int)

    fun dir(context: Context): File = File(context.filesDir, FOLDER).apply { mkdirs() }

    fun file(context: Context, name: String) = File(dir(context), name)

    fun thumb(context: Context, name: String) = File(dir(context), "${name.substringBeforeLast('.')}$THUMB_SUFFIX")

    fun uri(context: Context, name: String): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.files", file(context, name))

    /** Puts a stored image on the clipboard for any app to paste. */
    fun setClip(context: Context, name: String, label: String) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newUri(context.contentResolver, label, uri(context, name)))
    }

    /** The image a clip holds, or null for text and anything else. */
    fun imageUri(clip: ClipData): Uri? {
        val description = clip.description
        val image = (0 until description.mimeTypeCount).any { description.getMimeType(it).startsWith("image/") }
        if (!image || clip.itemCount == 0) return null
        return clip.getItemAt(0).uri
    }

    /** Reads the image at [uri]. Blocking. */
    fun prepare(context: Context, uri: Uri): Prepared? {
        val temp = tempFile(context)
        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { copyCapped(it, temp) } ?: false
        }.getOrDefault(false)
        if (!copied) {
            temp.delete()
            return null
        }
        return prepare(context, temp)
    }

    /**
     * Turns [source] into an image at most [MAX_EDGE] on its long side. A PNG
     * that fits, or an upright JPEG that fits, is kept byte for byte, so the
     * same image always gets the same name and a camera photo is not blown
     * up into a PNG many times its size. Anything else is decoded and saved
     * as PNG when it came as PNG or has see-through pixels, else as JPEG.
     * [source] is used up. Null when it is not an image.
     */
    fun prepare(context: Context, source: File): Prepared? {
        var out: File? = null
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(source.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var width = bounds.outWidth
            var height = bounds.outHeight
            val fits = max(width, height) <= MAX_EDGE
            val png = bounds.outMimeType == "image/png"
            val ext: String
            if (fits && png) {
                out = source
                ext = "png"
            } else if (fits && bounds.outMimeType == "image/jpeg" && upright(source)) {
                out = source
                ext = "jpg"
            } else {
                val scale = min(1f, MAX_EDGE.toFloat() / max(width, height))
                val bitmap = decode(source, width, height, scale) ?: return null
                width = bitmap.width
                height = bitmap.height
                val asPng = png || bitmap.hasAlpha()
                ext = if (asPng) "png" else "jpg"
                out = tempFile(context).also { file ->
                    file.outputStream().use {
                        if (asPng) {
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                        } else {
                            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)
                        }
                    }
                }
                bitmap.recycle()
            }
            return Prepared(out, "${sha256(out)}.$ext", width, height)
        } catch (e: Exception) {
            out?.delete()
            return null
        } finally {
            if (source != out) source.delete()
        }
    }

    /** No EXIF turn to apply, so the pixels as stored are the right way up. Unreadable counts as not upright. */
    private fun upright(file: File): Boolean = runCatching {
        val orientation = ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED
    }.getOrDefault(false)

    /** Whether [file] starts like a PNG; anything else in the store is a JPEG. */
    fun isPng(file: File): Boolean = runCatching {
        val head = ByteArray(PNG_SIGNATURE.size)
        val read = file.inputStream().use { it.read(head) }
        read == head.size && head.contentEquals(PNG_SIGNATURE)
    }.getOrDefault(false)

    /** [file] as a PNG in a new temp file, for a computer that only takes PNG. Null when it cannot be read. */
    fun pngCopy(context: Context, file: File): File? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val bitmap = decode(file, bounds.outWidth, bounds.outHeight, 1f) ?: return null
        var out: File? = null
        return try {
            out = tempFile(context)
            out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            out
        } catch (e: Exception) {
            out?.delete()
            null
        } finally {
            bitmap.recycle()
        }
    }

    /** Moves [prepared] into the store with its thumbnail. Returns its name. */
    internal fun keep(context: Context, prepared: Prepared): String {
        val target = file(context, prepared.name)
        // Copied, not moved: a file moved out of cacheDir would still count as cache.
        if (!target.exists()) prepared.file.copyTo(target)
        prepared.file.delete()
        val thumb = thumb(context, prepared.name)
        if (!thumb.exists()) {
            val scale = min(1f, THUMB_EDGE.toFloat() / min(prepared.width, prepared.height))
            decode(target, prepared.width, prepared.height, scale)?.let { bitmap ->
                thumb.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
        return prepared.name
    }

    /** Deletes stored images and thumbnails no row points at any more. */
    internal fun deleteUnused(context: Context, used: Set<String>) {
        val stems = used.map { it.substringBeforeLast('.') }.toSet()
        dir(context).listFiles()?.forEach { file ->
            val keep = if (file.name.endsWith(THUMB_SUFFIX)) file.name.removeSuffix(THUMB_SUFFIX) in stems else file.name in used
            if (!keep) file.delete()
        }
    }

    fun tempFile(context: Context): File {
        val dir = File(context.cacheDir, FOLDER).apply { mkdirs() }
        return File.createTempFile("clip", ".tmp", dir)
    }

    /** False when [input] is over [MAX_BYTES]. */
    private fun copyCapped(input: InputStream, target: File): Boolean {
        var total = 0L
        target.outputStream().use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_BYTES) return false
                out.write(buffer, 0, read)
            }
        }
        return total > 0
    }

    private fun decode(file: File, width: Int, height: Int, scale: Float): Bitmap? {
        val targetWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (height * scale).roundToInt().coerceAtLeast(1)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    // info.size is after any EXIF turn, which BitmapFactory's bounds leave out.
                    val size = info.size
                    val turned = width != height && size.width == height && size.height == width
                    if (turned) decoder.setTargetSize(targetHeight, targetWidth) else decoder.setTargetSize(targetWidth, targetHeight)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
        }
        var sample = 1
        while (width / (sample * 2) >= targetWidth && height / (sample * 2) >= targetHeight) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        if (bitmap.width == targetWidth && bitmap.height == targetHeight) return bitmap
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true).also { if (it != bitmap) bitmap.recycle() }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

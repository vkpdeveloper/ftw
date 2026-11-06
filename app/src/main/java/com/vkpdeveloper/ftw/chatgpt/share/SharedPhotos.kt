package com.vkpdeveloper.ftw.chatgpt.share

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Turns shared photos into `data:` URLs for an `input_image`. Each is
 * shrunk so its long side is at most [MAX_SIDE] px and kept in memory only.
 */
object SharedPhotos {
    const val MAX_SIDE = 1536
    private const val QUALITY = 85

    /** One data URL per photo that could be read; unreadable ones are skipped. */
    fun dataUrls(resolver: ContentResolver, uris: List<Uri>): List<String> = uris.mapNotNull { uri ->
        runCatching { encode(resolver, uri) }.getOrNull()
    }

    private fun encode(resolver: ContentResolver, uri: Uri): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // A bounds-only decode always returns null; the sizes land in [bounds].
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val (width, height) = fitted(decoded.width, decoded.height)
        val scaled = if (width == decoded.width && height == decoded.height) decoded else Bitmap.createScaledBitmap(decoded, width, height, true)
        val bytes = ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
            out.toByteArray()
        }
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        return "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    /** The largest power of two that still leaves the long side at or above [MAX_SIDE]. */
    internal fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= MAX_SIDE) sample *= 2
        return sample
    }

    /** Width and height with the long side at most [MAX_SIDE], aspect kept. */
    internal fun fitted(width: Int, height: Int): Pair<Int, Int> {
        val long = max(width, height)
        if (long <= MAX_SIDE) return width to height
        val scale = MAX_SIDE.toFloat() / long
        return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
    }
}

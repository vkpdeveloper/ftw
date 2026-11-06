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
 * Turns photos into `data:` URLs for an `input_image`. Each is shrunk so its
 * long side is at most [MAX_SIDE] px (or a given smaller side, for the
 * thumbnails chat keeps with a message).
 */
object SharedPhotos {
    const val MAX_SIDE = 1536
    const val THUMB_SIDE = 240
    private const val QUALITY = 85

    /** One data URL per photo that could be read; unreadable ones are skipped. */
    fun dataUrls(resolver: ContentResolver, uris: List<Uri>, maxSide: Int = MAX_SIDE): List<String> = uris.mapNotNull { uri ->
        runCatching { encode(resolver, uri, maxSide) }.getOrNull()
    }

    private fun encode(resolver: ContentResolver, uri: Uri, maxSide: Int): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // A bounds-only decode always returns null; the sizes land in [bounds].
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxSide) }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val (width, height) = fitted(decoded.width, decoded.height, maxSide)
        val scaled = if (width == decoded.width && height == decoded.height) decoded else Bitmap.createScaledBitmap(decoded, width, height, true)
        val bytes = ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
            out.toByteArray()
        }
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        return "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    /** The largest power of two that still leaves the long side at or above [maxSide]. */
    internal fun sampleSize(width: Int, height: Int, maxSide: Int = MAX_SIDE): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= maxSide) sample *= 2
        return sample
    }

    /** Width and height with the long side at most [maxSide], aspect kept. */
    internal fun fitted(width: Int, height: Int, maxSide: Int = MAX_SIDE): Pair<Int, Int> {
        val long = max(width, height)
        if (long <= maxSide) return width to height
        val scale = maxSide.toFloat() / long
        return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
    }
}

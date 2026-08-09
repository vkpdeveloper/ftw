package com.vkpdeveloper.ftw.helper

import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.createBitmap
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Frosted-glass window background for full-screen "screen" activities
 * (Settings, ChatGPT): the current wallpaper, heavily blurred, under a strong
 * scrim so text keeps near-solid-background contrast.
 *
 * This deliberately does NOT use the S+ cross-window blur
 * ([android.view.Window.setBackgroundBlurRadius]): the system disables that
 * whenever battery saver or "reduce transparency" is on, and several OEMs ship
 * it off — which read as "blur sometimes works". Instead the wallpaper is
 * blurred once here and set as an opaque background, which cannot be turned
 * off underneath us.
 *
 * The blur itself is downscale-to-tiny + repeated box blur (≈ gaussian) +
 * filtered upscale at draw time. At this strength the wallpaper reads as soft
 * colour texture, never as content, so nothing behind the text competes with
 * it.
 *
 * Wallpaper access: [WallpaperManager.getDrawable] throws for apps targeting
 * 33+ without MANAGE_EXTERNAL_STORAGE. Everything here is wrapped, and the
 * fallback chain is: blurred wallpaper → gradient built from
 * [WallpaperManager.getWallpaperColors] (never restricted, still wallpaper-
 * tinted) → solid black/white. Every step is opaque and scrimmed, so text is
 * always on a calm, high-contrast surface.
 */
object WallpaperBlur {

    /** Working width of the blur bitmap; height follows the screen aspect. */
    private const val SMALL_WIDTH = 64

    /** Box-blur radius (px on the tiny bitmap) and passes; 3 passes ≈ gaussian. */
    private const val BLUR_RADIUS = 6
    private const val BLUR_PASSES = 3

    /**
     * 80% scrim. Screens layer their own ~25% shade panels on top; combined,
     * text contrast stays within a few percent of the pure black/white
     * background the screens were designed on.
     */
    private const val SCRIM_NIGHT = 0xCC000000.toInt()
    private const val SCRIM_DAY = 0xCCFFFFFF.toInt()

    /** Blurred wallpaper cache, keyed by wallpaper id + night mode. */
    private var cacheKey: Long = Long.MIN_VALUE
    private var cacheBitmap: Bitmap? = null

    fun install(activity: AppCompatActivity) {
        // Solid base immediately: never a transparent frame (ChatGpt's theme is
        // see-through) and never a black flash while the blur is computed.
        activity.window.setBackgroundDrawable(ColorDrawable(fallbackColor(activity)))

        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            // onStart, not onCreate: SettingsActivity is singleTask, so the
            // same instance can be re-shown after the user changed wallpaper.
            override fun onStart(owner: LifecycleOwner) = refresh(activity)
        })
    }

    private fun refresh(activity: AppCompatActivity) {
        Thread {
            val drawable = backdrop(activity)
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    activity.window.setBackgroundDrawable(drawable)
                }
            }
        }.start()
    }

    private fun fallbackColor(context: Context): Int = if (isNight(context)) Color.BLACK else Color.WHITE

    private fun isNight(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun backdrop(context: Context): Drawable {
        val night = isNight(context)
        val scrim = ColorDrawable(if (night) SCRIM_NIGHT else SCRIM_DAY)
        val bitmap = blurredWallpaper(context, night)
            ?: return ColorDrawable(fallbackColor(context))
        // BitmapDrawable upscales the tiny bitmap with bilinear filtering at
        // draw time — free extra smoothing on top of the box blur.
        return LayerDrawable(arrayOf(BitmapDrawable(context.resources, bitmap), scrim))
    }

    @Synchronized
    private fun blurredWallpaper(context: Context, night: Boolean): Bitmap? {
        val wm = WallpaperManager.getInstance(context)

        val wallpaperId = runCatching { wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM) }
            .getOrDefault(0)
        val key = wallpaperId.toLong() shl 1 or (if (night) 1L else 0L)
        cacheBitmap?.let { if (key == cacheKey) return it }

        val metrics = context.resources.displayMetrics
        val w = SMALL_WIDTH
        val h = (w * metrics.heightPixels.toFloat() / metrics.widthPixels).toInt().coerceAtLeast(w)

        val small = createBitmap(w, h)
        val canvas = Canvas(small)

        // Restricted on 33+ (and on some OEMs earlier) — treat any failure,
        // including a null or zero-sized drawable, as "not readable".
        val wallpaper = runCatching { wm.drawable }.getOrNull()
        if (wallpaper != null && wallpaper.intrinsicWidth > 0 && wallpaper.intrinsicHeight > 0) {
            // Center-crop so the backdrop matches what the home screen shows.
            val scale = maxOf(
                w.toFloat() / wallpaper.intrinsicWidth,
                h.toFloat() / wallpaper.intrinsicHeight,
            )
            val dw = (wallpaper.intrinsicWidth * scale).toInt()
            val dh = (wallpaper.intrinsicHeight * scale).toInt()
            val left = (w - dw) / 2
            val top = (h - dh) / 2
            wallpaper.setBounds(left, top, left + dw, top + dh)
            wallpaper.draw(canvas)
        } else if (!drawColorsGradient(canvas, wm, w, h)) {
            return null
        }

        boxBlur(small, BLUR_RADIUS, BLUR_PASSES)

        cacheKey = key
        cacheBitmap = small
        return small
    }

    /**
     * Wallpaper-tinted gradient for when the bitmap itself is unreadable:
     * [WallpaperManager.getWallpaperColors] stays available on every API level
     * that has it (O_MR1+), no permission involved.
     */
    private fun drawColorsGradient(
        canvas: Canvas,
        wm: WallpaperManager,
        w: Int,
        h: Int,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return false
        val colors = runCatching { wm.getWallpaperColors(WallpaperManager.FLAG_SYSTEM) }
            .getOrNull() ?: return false

        val primary = colors.primaryColor.toArgb()
        val secondary = colors.secondaryColor?.toArgb() ?: primary
        val tertiary = colors.tertiaryColor?.toArgb() ?: secondary

        val paint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, w * 0.35f, h.toFloat(),
                intArrayOf(primary, secondary, tertiary),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        return true
    }

    /** In-place box blur; [passes] ≥ 3 approximates a gaussian. */
    private fun boxBlur(bitmap: Bitmap, radius: Int, passes: Int) {
        val w = bitmap.width
        val h = bitmap.height
        val src = IntArray(w * h)
        val dst = IntArray(w * h)
        bitmap.getPixels(src, 0, w, 0, 0, w, h)
        repeat(passes) {
            blurPass(src, dst, w, h, radius) // horizontal
            blurPass(dst, src, h, w, radius) // vertical (on transposed output)
        }
        bitmap.setPixels(src, 0, w, 0, 0, w, h)
    }

    /**
     * One horizontal box-blur pass over a [w]x[h] image in [src], writing the
     * result *transposed* into [dst] — two calls make one full H+V pass while
     * always reading rows sequentially.
     */
    private fun blurPass(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val div = radius * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var r = 0; var g = 0; var b = 0
            // Prime the window, clamping at the left edge.
            for (i in -radius..radius) {
                val p = src[row + i.coerceIn(0, w - 1)]
                r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            for (x in 0 until w) {
                dst[x * h + y] = 0xFF000000.toInt() or
                    ((r / div) shl 16) or ((g / div) shl 8) or (b / div)
                val add = src[row + (x + radius + 1).coerceAtMost(w - 1)]
                val sub = src[row + (x - radius).coerceAtLeast(0)]
                r += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                g += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                b += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }
}

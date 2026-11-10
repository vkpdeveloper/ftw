package com.vkpdeveloper.ftw.widgets

import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.util.SparseIntArray
import kotlin.math.ceil

/** The math behind a widget's look and size on the Widgets page. */
object WidgetLook {
    const val COLUMNS = 4
    const val MAX_ROWS = 6

    private val PALETTES = listOf("accent1", "accent2", "accent3", "neutral1", "neutral2")
    private val SHADES = listOf(0, 10, 50, 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000)

    /**
     * How much of the ink a dynamic color shade becomes: 0 is the background,
     * 1 the ink. A dark widget draws text in light shades and surfaces in dark
     * ones; a light widget the other way round.
     */
    fun inkWeight(shade: Int, widgetDark: Boolean): Float {
        val distanceFromWhite = if (widgetDark) shade else 1000 - shade
        return ((750f - distanceFromWhite) / 450f).coerceIn(0f, 1f)
    }

    fun shadeColor(shade: Int, widgetDark: Boolean, ink: Int, background: Int): Int =
        blend(background, ink, inkWeight(shade, widgetDark))

    /** Every system dynamic color token, mapped onto FTW's background and ink. Android 12+. */
    fun colorResources(context: Context, widgetDark: Boolean, ink: Int, background: Int): SparseIntArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val out = SparseIntArray()
        for (palette in PALETTES) for (shade in SHADES) {
            val id = context.resources.getIdentifier("system_${palette}_$shade", "color", "android")
            if (id != 0) out.put(id, shadeColor(shade, widgetDark, ink, background))
        }
        return out
    }

    /**
     * A 4x5 color matrix: greyscale, then [background] for black and [ink]
     * for white. [invert] flips it first, for widgets drawn light on purpose,
     * so their surface becomes the background and their text the ink.
     * Alpha passes through, so transparent parts stay transparent.
     */
    fun inkMatrix(ink: Int, background: Int, invert: Boolean): FloatArray {
        fun row(bg: Int, fg: Int): FloatArray {
            val span = (fg - bg) / 255f
            val sign = if (invert) -1f else 1f
            val offset = if (invert) fg.toFloat() else bg.toFloat()
            return floatArrayOf(sign * span * LUMA_R, sign * span * LUMA_G, sign * span * LUMA_B, 0f, offset)
        }
        return row(Color.red(background), Color.red(ink)) +
            row(Color.green(background), Color.green(ink)) +
            row(Color.blue(background), Color.blue(ink)) +
            floatArrayOf(0f, 0f, 0f, 1f, 0f)
    }

    /**
     * True when the widget, drawn over black, is mostly light. Transparent
     * pixels count as dark, so white text over nothing reads as a dark widget.
     */
    fun isMostlyLight(pixels: IntArray): Boolean {
        if (pixels.isEmpty()) return false
        var sum = 0.0
        for (p in pixels) {
            val luma = (LUMA_R * Color.red(p) + LUMA_G * Color.green(p) + LUMA_B * Color.blue(p)) / 255f
            sum += luma * Color.alpha(p) / 255f
        }
        return sum / pixels.size > 0.5
    }

    data class SpanRange(val min: Int, val default: Int, val max: Int) {
        fun clamp(span: Int) = span.coerceIn(min, max)
    }

    /**
     * Grid spans for one axis, from the provider's sizes in dp. Not resizable
     * on this axis means one fixed span. No max size means up to [limit].
     */
    fun spanRange(
        minDp: Float,
        minResizeDp: Float,
        maxResizeDp: Float,
        targetCells: Int,
        resizable: Boolean,
        cellDp: Float,
        limit: Int,
    ): SpanRange {
        fun cells(dp: Float) = ceil(dp / cellDp - 0.01f).toInt().coerceIn(1, limit)
        val default = if (targetCells > 0) targetCells.coerceIn(1, limit) else cells(minDp)
        if (!resizable) return SpanRange(default, default, default)
        val min = minOf(cells(if (minResizeDp > 0) minResizeDp else minDp), default)
        val max = if (maxResizeDp > 0) maxOf(cells(maxResizeDp), default) else limit
        return SpanRange(min, default, max)
    }

    /** Width and height span ranges for [info] on a grid of [cellDp] square cells. */
    fun spans(info: AppWidgetProviderInfo, density: Float, cellDp: Float): Pair<SpanRange, SpanRange> {
        val s = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val x = spanRange(
            minDp = info.minWidth / density,
            minResizeDp = info.minResizeWidth / density,
            maxResizeDp = if (s) info.maxResizeWidth / density else 0f,
            targetCells = if (s) info.targetCellWidth else 0,
            resizable = info.resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL != 0,
            cellDp = cellDp,
            limit = COLUMNS,
        )
        val y = spanRange(
            minDp = info.minHeight / density,
            minResizeDp = info.minResizeHeight / density,
            maxResizeDp = if (s) info.maxResizeHeight / density else 0f,
            targetCells = if (s) info.targetCellHeight else 0,
            resizable = info.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL != 0,
            cellDp = cellDp,
            limit = MAX_ROWS,
        )
        return x to y
    }

    private fun blend(from: Int, to: Int, t: Float): Int = Color.argb(
        255,
        (Color.red(from) + (Color.red(to) - Color.red(from)) * t).toInt(),
        (Color.green(from) + (Color.green(to) - Color.green(from)) * t).toInt(),
        (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t).toInt(),
    )

    private const val LUMA_R = 0.2126f
    private const val LUMA_G = 0.7152f
    private const val LUMA_B = 0.0722f
}

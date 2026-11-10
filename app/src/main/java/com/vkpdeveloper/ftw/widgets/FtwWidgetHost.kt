package com.vkpdeveloper.ftw.widgets

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.util.SparseIntArray
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AdapterView
import android.widget.RemoteViews
import android.widget.TextView

/** What FTW does to a widget's drawing. Every part is optional; all null is the widget as it is. */
class WidgetViewLook(
    /** System color token overrides, Android 12+ ([WidgetColors.MATCH]). */
    val colorResources: SparseIntArray? = null,
    /** Ink and background for [WidgetColors.INK]. */
    val inkFilter: InkFilter? = null,
    /** The FTW font at a weight and slant, when the widget's font option is on. */
    val typeface: ((weight: Int, italic: Boolean) -> Typeface)? = null,
)

data class InkFilter(val ink: Int, val background: Int)

class FtwWidgetHost(context: Context) : AppWidgetHost(context, WidgetsLab.HOST_ID) {
    private var nextLook: WidgetViewLook? = null

    /** [createView] with [look] in place before the widget's first update arrives. */
    fun createView(context: Context, id: Int, info: AppWidgetProviderInfo, look: WidgetViewLook): FtwWidgetView {
        nextLook = look
        try {
            return createView(context, id, info) as FtwWidgetView
        } finally {
            nextLook = null
        }
    }

    override fun onCreateView(context: Context, appWidgetId: Int, appWidget: AppWidgetProviderInfo?): AppWidgetHostView =
        FtwWidgetView(context, nextLook ?: WidgetViewLook())
}

/**
 * A widget with FTW's look laid over it. The font is set again after every
 * update from the provider and on every layout, which also catches the rows
 * of list and grid widgets as they load. The ink filter samples the widget
 * after it changes to decide whether to invert it first.
 */
class FtwWidgetView(context: Context, private val look: WidgetViewLook) : AppWidgetHostView(context) {
    private val ownTypefaces = HashSet<Typeface>()
    private var inverted = false
    private var reportedSize: Pair<Float, Float>? = null

    private val onLayout = ViewTreeObserver.OnGlobalLayoutListener {
        applyFont(this)
        if (look.inkFilter != null) scheduleSample()
    }
    private val sample = Runnable {
        val light = sampleLight() ?: return@Runnable
        if (light != inverted) {
            inverted = light
            applyInk()
        }
    }

    init {
        applyInk()
    }

    override fun setAppWidget(appWidgetId: Int, info: AppWidgetProviderInfo?) {
        super.setAppWidget(appWidgetId, info)
        // Only once the info is set: before that, setColorResources inflates the
        // error view, and a provider that hasn't sent views yet would never replace it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) look.colorResources?.let { setColorResources(it) }
    }

    override fun updateAppWidget(remoteViews: RemoteViews?) {
        super.updateAppWidget(remoteViews)
        applyFont(this)
        if (look.inkFilter != null) scheduleSample()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (look.typeface != null || look.inkFilter != null) viewTreeObserver.addOnGlobalLayoutListener(onLayout)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalLayoutListener(onLayout)
        removeCallbacks(sample)
        super.onDetachedFromWindow()
    }

    /** Tells the provider the size it is drawn at, once per change. */
    fun reportSize(widthDp: Float, heightDp: Float) {
        val size = widthDp to heightDp
        if (reportedSize == size) return
        reportedSize = size
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            updateAppWidgetSize(Bundle(), listOf(SizeF(widthDp, heightDp)))
        } else {
            @Suppress("DEPRECATION")
            updateAppWidgetSize(null, widthDp.toInt(), heightDp.toInt(), widthDp.toInt(), heightDp.toInt())
        }
    }

    private fun applyFont(view: View) {
        val pick = look.typeface ?: return
        when (view) {
            is TextView -> {
                val current = view.typeface
                if (current != null && current in ownTypefaces) return
                val weight = when {
                    current == null -> 400
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> current.weight
                    current.isBold -> 700
                    else -> 400
                }
                val next = pick(weight, current?.isItalic == true)
                ownTypefaces += next
                view.typeface = next
            }
            is ViewGroup -> {
                // List and grid rows are added without a layout pass when they scroll in.
                if (view is AdapterView<*>) view.setOnHierarchyChangeListener(rowWatcher)
                for (i in 0 until view.childCount) applyFont(view.getChildAt(i))
            }
        }
    }

    private val rowWatcher = object : OnHierarchyChangeListener {
        override fun onChildViewAdded(parent: View?, child: View?) {
            child?.let { applyFont(it) }
        }

        override fun onChildViewRemoved(parent: View?, child: View?) = Unit
    }

    private fun applyInk() {
        val filter = look.inkFilter
        if (filter == null) {
            setLayerType(LAYER_TYPE_NONE, null)
            return
        }
        val matrix = WidgetLook.inkMatrix(filter.ink, filter.background, inverted)
        setLayerType(LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) })
    }

    private fun scheduleSample() {
        removeCallbacks(sample)
        postDelayed(sample, SAMPLE_DELAY_MS)
    }

    /** Draws the widget small, without the filter, and reads whether it is mostly light. */
    private fun sampleLight(): Boolean? {
        if (width == 0 || height == 0) return null
        val w = (width * SAMPLE_SCALE).toInt().coerceAtLeast(1)
        val h = (height * SAMPLE_SCALE).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(bitmap)
            canvas.scale(w / width.toFloat(), h / height.toFloat())
            draw(canvas)
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            WidgetLook.isMostlyLight(pixels)
        } catch (e: RuntimeException) {
            // A hardware bitmap inside the widget can't be drawn in software.
            null
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val SAMPLE_SCALE = 0.25f
        const val SAMPLE_DELAY_MS = 400L
    }
}

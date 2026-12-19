package com.vkpdeveloper.ftw.link

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.View

/**
 * The outlines Dev Mode's Inspect overlay draws over a test app ([DevInspector]):
 * a thin line around every element, amber where the accessibility check found
 * a problem, and the selected one filled with its id. It sits in a window that
 * never takes touches, so it only draws.
 */
@SuppressLint("ViewConstructor")
internal class DevInspectorView(context: Context) : View(context) {
    /** One element to outline, in screen pixels. */
    class Box(val l: Int, val t: Int, val r: Int, val b: Int, val issue: Boolean)

    private val density = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = Color.argb(170, 0, 188, 212)
    }
    private val warn = Paint(line).apply {
        strokeWidth = density * 1.5f
        color = Color.argb(220, 255, 179, 0)
    }
    private val chosen = Paint(line).apply {
        strokeWidth = density * 2.5f
        color = Color.rgb(233, 30, 99)
    }
    private val chosenFill = Paint().apply { color = Color.argb(40, 233, 30, 99) }
    private val tagBack = Paint().apply { color = Color.argb(230, 233, 30, 99) }
    private val tagText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
    }

    private var boxes: List<Box> = emptyList()
    private var selected: Box? = null
    private var tag: String? = null
    private val here = IntArray(2)
    private val rect = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun show(next: List<Box>, pick: Box?, label: String?) {
        boxes = next
        selected = pick
        tag = label
        invalidate()
    }

    fun clear() = show(emptyList(), null, null)

    override fun onDraw(canvas: Canvas) {
        if (boxes.isEmpty() && selected == null) return
        // The boxes are in screen pixels; the window may not start at the screen's corner.
        getLocationOnScreen(here)
        canvas.save()
        canvas.translate(-here[0].toFloat(), -here[1].toFloat())
        for (box in boxes) {
            rect.set(box.l.toFloat(), box.t.toFloat(), box.r.toFloat(), box.b.toFloat())
            canvas.drawRect(rect, if (box.issue) warn else line)
        }
        selected?.let { box ->
            rect.set(box.l.toFloat(), box.t.toFloat(), box.r.toFloat(), box.b.toFloat())
            canvas.drawRect(rect, chosenFill)
            canvas.drawRect(rect, chosen)
            tag?.let { label ->
                val pad = 4 * density
                val w = tagText.measureText(label) + pad * 2
                val h = tagText.textSize + pad * 2
                // Above the element, or inside its top when it sits at the screen's top.
                val top = if (box.t - h >= here[1]) box.t - h else box.t.toFloat()
                rect.set(box.l.toFloat(), top, box.l + w, top + h)
                canvas.drawRect(rect, tagBack)
                canvas.drawText(label, box.l + pad, top + pad - tagText.ascent(), tagText)
            }
        }
        canvas.restore()
    }
}

package com.vkpdeveloper.ftw.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import com.vkpdeveloper.ftw.R

/**
 * Minimal ring/donut chart used by the Budget section.
 *
 * Stays inside the FTW design language by drawing only with the theme's
 * primaryColor at graded opacities (so it works equally well in light/dark).
 * No fills, just a thin stroked ring with separators between slices.
 */
class PieChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    data class Slice(val label: String, val value: Double)

    private val slices = mutableListOf<Slice>()
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val backgroundRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val arcRect = RectF()

    private var primaryColor: Int = 0xFF000000.toInt()
    private var faintColor: Int = 0x33000000

    init {
        resolveThemeColors()
    }

    private fun resolveThemeColors() {
        val typed = TypedValue()
        if (context.theme.resolveAttribute(R.attr.primaryColor, typed, true)) {
            primaryColor = typed.data
        }
        if (context.theme.resolveAttribute(R.attr.primaryShadeDarkColor, typed, true)) {
            faintColor = typed.data
        }
    }

    fun setSlices(newSlices: List<Slice>) {
        slices.clear()
        slices.addAll(newSlices)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val padding = paddingLeft.coerceAtLeast(paddingTop).toFloat()
        val size = (width.coerceAtMost(height)).toFloat() - padding * 2f
        if (size <= 0f) return

        val strokeWidth = (size * 0.16f)
        ringPaint.strokeWidth = strokeWidth
        backgroundRingPaint.strokeWidth = strokeWidth
        backgroundRingPaint.color = faintColor

        val cx = width / 2f
        val cy = height / 2f
        val radius = size / 2f - strokeWidth / 2f
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        // background ring (full circle in faint primary)
        canvas.drawCircle(cx, cy, radius, backgroundRingPaint)

        val total = slices.sumOf { it.value }
        if (total <= 0.0) return

        // gap (in degrees) between slices for a clean separated look
        val gapDegrees = if (slices.size > 1) 2f else 0f
        val totalGaps = gapDegrees * slices.size
        val drawableSweep = 360f - totalGaps

        // graded opacities so each slice is visually distinct while staying monochrome
        val opacities = floatArrayOf(1.0f, 0.78f, 0.58f, 0.42f, 0.30f, 0.22f, 0.16f, 0.12f, 0.10f, 0.08f)

        var startAngle = -90f
        slices.forEachIndexed { index, slice ->
            val sweep = ((slice.value / total) * drawableSweep).toFloat()
            val opacity = opacities[index.coerceAtMost(opacities.size - 1)]
            ringPaint.color = applyAlpha(primaryColor, opacity)
            canvas.drawArc(arcRect, startAngle, sweep, false, ringPaint)
            startAngle += sweep + gapDegrees
        }
    }

    private fun applyAlpha(color: Int, alpha: Float): Int {
        val a = ((color ushr 24) and 0xFF) * alpha
        val clampedA = a.coerceIn(0f, 255f).toInt()
        return (clampedA shl 24) or (color and 0x00FFFFFF)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            DEFAULT_SIZE_DP,
            resources.displayMetrics
        ).toInt()
        val w = resolveSize(desired, widthMeasureSpec)
        val h = resolveSize(desired, heightMeasureSpec)
        // keep it square
        val s = w.coerceAtMost(h)
        setMeasuredDimension(s, s)
    }

    companion object {
        private const val DEFAULT_SIZE_DP = 160f
    }
}

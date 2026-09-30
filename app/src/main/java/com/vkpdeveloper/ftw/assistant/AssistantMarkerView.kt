package com.vkpdeveloper.ftw.assistant

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.R

/** The artwork retracts to the edge; the 48dp touch target stays in place. */
internal class AssistantMarkerView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private val microphone =
        ContextCompat.getDrawable(context, R.drawable.ic_assistant_mic)!!.mutate()
    private var retraction = 0f
    private var animator: ValueAnimator? = null
    private var gestureCanceled = false
    private var gestureActivated = false
    private val gestures =
        GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(event: MotionEvent) = true

                override fun onDoubleTapEvent(event: MotionEvent): Boolean {
                    if (event.actionMasked == MotionEvent.ACTION_UP) activateGesture()
                    return true
                }

                override fun onLongPress(event: MotionEvent) {
                    activateGesture()
                }
            },
        )
    var onLeft = false
        set(value) {
            field = value
            invalidate()
        }

    init {
        microphone.setTint(Color.WHITE)
        isClickable = true
        isFocusable = true
        contentDescription = "FTW assistant. Double tap or hold to speak, drag to move."
    }

    fun handleTouch(event: MotionEvent, dragging: Boolean) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            gestureCanceled = false
            gestureActivated = false
        }
        if (
            dragging ||
                event.pointerCount > 1 ||
                event.actionMasked == MotionEvent.ACTION_POINTER_DOWN ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            cancelGesture()
        }
        if (!gestureCanceled) gestures.onTouchEvent(event)
    }

    fun cancelGesture() {
        gestureCanceled = true
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        gestures.onTouchEvent(cancel)
        cancel.recycle()
    }

    private fun activateGesture() {
        if (gestureCanceled || gestureActivated) return
        gestureActivated = true
        performClick()
    }

    fun retract(retracted: Boolean) {
        animator?.cancel()
        val target = if (retracted) 1f else 0f
        contentDescription =
            if (retracted) "FTW assistant. Edge tab. Double tap or hold to speak, drag to move."
            else "FTW assistant. Double tap or hold to speak, drag to move."
        if (retraction == target) return
        animator =
            ValueAnimator.ofFloat(retraction, target).apply {
                duration = 200
                addUpdateListener {
                    retraction = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        canvas.scale(density, density)
        val targetLeft = if (onLeft) -10f else 34f
        val targetRight = if (onLeft) 14f else 58f
        bounds.set(
            10 + (targetLeft - 10) * retraction,
            10 - 3 * retraction,
            38 + (targetRight - 38) * retraction,
            38 + 3 * retraction,
        )
        val radius = 14 - 5 * retraction
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(37, 39, 41)
        canvas.drawRoundRect(bounds, radius, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = .7f
        paint.color = Color.rgb(98, 100, 102)
        canvas.drawRoundRect(bounds, radius, radius, paint)
        microphone.alpha = ((1 - retraction) * 255).toInt()
        microphone.setBounds(16, 16, 32, 32)
        microphone.draw(canvas)
        paint.color = Color.WHITE
        paint.alpha = (retraction * 255).toInt()
        paint.strokeWidth = 2f
        paint.strokeCap = Paint.Cap.ROUND
        val center = 24f + ((if (onLeft) 7f else 41f) - 24f) * retraction
        canvas.drawLine(center, 20f, center, 28f, paint)
        canvas.restore()
    }

    override fun onDetachedFromWindow() {
        cancelGesture()
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}

package com.vkpdeveloper.ftw.link

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import android.view.animation.AnimationUtils
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * What Show pointer draws ([AgentPointer]): a small pointer in the agent's
 * colour that glides along a soft arc to each place the agent acts, with a
 * tapering comet tail behind it; a tap dips it and sends out a ring, a long
 * press holds the ring, typing pulses, and a swipe or scroll drags it along
 * the gesture's own path. Frames are asked for only while something moves;
 * at rest it draws once and stops. Main thread only.
 *
 * Steps arrive in screen pixels and play one after another. When the agent
 * runs ahead of the drawing, waiting steps are hurried and plain moves dropped,
 * so the pointer never lags far behind what the agent does.
 */
@SuppressLint("ViewConstructor")
internal class AgentPointerView(context: Context) : View(context) {
    sealed class Step(val x: Float, val y: Float) {
        class Tap(x: Float, y: Float, val long: Boolean) : Step(x, y)
        class Type(x: Float, y: Float) : Step(x, y)
        class Move(x: Float, y: Float) : Step(x, y)
        /** A swipe or scroll along [path] (x, y pairs) over [ms]. */
        class Drag(val path: FloatArray, val ms: Long) : Step(path[0], path[1])
    }

    private val dp = resources.displayMetrics.density

    // Where the pointer is drawn, in this view's pixels.
    private var px = 0f
    private var py = 0f
    private var placed = false
    /** Where to start, in screen pixels, until the view knows where its window sits. */
    private var startAt: Pair<Float, Float>? = null

    private val queue = ArrayDeque<Step>()
    private var step: Step? = null
    private var phase = Phase.IDLE
    private var phaseStart = 0L
    private var phaseMs = 0L
    // The glide under way: from, the curve's bend, and to.
    private var gx0 = 0f
    private var gy0 = 0f
    private var gcx = 0f
    private var gcy = 0f
    private var gx1 = 0f
    private var gy1 = 0f

    private enum class Phase { IDLE, GLIDE, PRESS_DOWN, DRAG, HOLD }

    private class Ring(val x: Float, val y: Float, val start: Long, val life: Long, val from: Float, val to: Float)
    private val rings = ArrayList<Ring>()
    /** Presses (start, length) the pointer's size follows. */
    private val presses = ArrayList<LongArray>()
    private var heldDown = false
    private var heldScale = 1f

    // The comet tail: recent positions of the pointer's body, oldest first.
    private val tailX = FloatArray(TAIL_POINTS)
    private val tailY = FloatArray(TAIL_POINTS)
    private val tailT = LongArray(TAIL_POINTS)
    private var tailCount = 0

    private var lean = 0f
    private var appearAt = 0L

    private var color = AgentPointerRules.DEFAULT_COLOR
    private var colorFrom = color
    private var colorAt = 0L

    private val pointer = Path().apply {
        moveTo(0f, 0f)
        lineTo(3.6f * dp, 15.2f * dp)
        lineTo(7.6f * dp, 8.8f * dp)
        lineTo(15.2f * dp, 4.6f * dp)
        close()
    }
    private val corners = CornerPathEffect(1.8f * dp)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; pathEffect = corners }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * dp
        strokeJoin = Paint.Join.ROUND
        pathEffect = corners
    }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f * dp
        strokeJoin = Paint.Join.ROUND
        pathEffect = corners
        color = Color.argb(60, 0, 0, 0)
    }
    private val ringStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ringFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tailPath = Path()
    private val location = IntArray(2)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        isClickable = false
        isFocusable = false
    }

    /** The agent's colour; a change blends over a quarter second. */
    fun setColor(next: Int) {
        if (next == color) return
        colorFrom = currentColor(AnimationUtils.currentAnimationTimeMillis())
        color = next
        colorAt = AnimationUtils.currentAnimationTimeMillis()
        postInvalidateOnAnimation()
    }

    /** Shows the pointer, growing in where it was, or low in the middle of the screen the first time. */
    fun appear() {
        placeStart()
        if (!placed && width > 0 && height > 0) {
            px = width / 2f
            py = height * 0.62f
            placed = true
        }
        appearAt = AnimationUtils.currentAnimationTimeMillis()
        tailCount = 0
        postInvalidateOnAnimation()
    }

    /** Starts at ([x], [y]) in screen pixels, where it was when it last stepped aside. */
    fun placeAt(x: Float, y: Float) {
        startAt = x to y
        placed = false
        placeStart()
    }

    /** Where the pointer is, in screen pixels; null before it has a place. */
    fun screenPosition(): Pair<Float, Float>? {
        if (!placed) return startAt
        getLocationOnScreen(location)
        return px + location[0] to py + location[1]
    }

    private fun placeStart() {
        val at = startAt ?: return
        if (!isAttachedToWindow || width == 0 || height == 0) return
        getLocationOnScreen(location)
        px = (at.first - location[0]).coerceIn(0f, width.toFloat())
        py = (at.second - location[1]).coerceIn(0f, height.toFloat())
        placed = true
        startAt = null
    }

    /** Plays [next] after the steps before it. */
    fun play(next: Step) {
        val local = toLocal(next)
        // Keep up: plain moves that haven't started give way, then the oldest of the rest.
        if (queue.size >= MAX_WAITING) queue.removeAll { it is Step.Move }
        while (queue.size >= MAX_WAITING) queue.removeFirst()
        queue.addLast(local)
        postInvalidateOnAnimation()
    }

    /** Forgets the steps not yet played, as when the agent stops. */
    fun clear() {
        queue.clear()
        step = null
        phase = Phase.IDLE
        heldDown = false
        presses.clear()
        rings.clear()
    }

    /** Screen pixels to this view's: the window may not start at the screen's corner. */
    private fun toLocal(s: Step): Step {
        getLocationOnScreen(location)
        val ox = location[0].toFloat()
        val oy = location[1].toFloat()
        if (ox == 0f && oy == 0f) return s
        return when (s) {
            is Step.Tap -> Step.Tap(s.x - ox, s.y - oy, s.long)
            is Step.Type -> Step.Type(s.x - ox, s.y - oy)
            is Step.Move -> Step.Move(s.x - ox, s.y - oy)
            is Step.Drag -> Step.Drag(FloatArray(s.path.size) { i -> s.path[i] - if (i % 2 == 0) ox else oy }, s.ms)
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (!placed) appear()
        if (!placed) return
        val now = AnimationUtils.currentAnimationTimeMillis()
        advance(now)
        remember(now)
        val c = currentColor(now)
        drawTail(canvas, now, c)
        drawRings(canvas, now, c)
        drawPointer(canvas, now, c)
        if (moving(now)) postInvalidateOnAnimation()
    }

    // ---- motion ---------------------------------------------------------------

    private fun advance(now: Long) {
        // A few passes at most: a step that ends this frame lets the next one start in it.
        repeat(4) {
            when (phase) {
                Phase.IDLE -> {
                    val next = queue.removeFirstOrNull() ?: return
                    step = next
                    startGlide(next.x, next.y, now)
                }
                Phase.GLIDE -> {
                    val t = if (phaseMs <= 0L) 1f else (now - phaseStart).toFloat() / phaseMs
                    if (t < 1f) {
                        val e = AgentPointerRules.ease(t)
                        px = AgentPointerRules.bezier(gx0, gcx, gx1, e)
                        py = AgentPointerRules.bezier(gy0, gcy, gy1, e)
                        return
                    }
                    px = gx1
                    py = gy1
                    arrived(now)
                }
                Phase.PRESS_DOWN -> {
                    if (now - phaseStart < phaseMs) return
                    val drag = step as? Step.Drag ?: return finish()
                    phase = Phase.DRAG
                    phaseStart = now
                    phaseMs = drag.ms.coerceIn(120L, 1_200L)
                }
                Phase.DRAG -> {
                    val drag = step as? Step.Drag ?: return finish()
                    val t = (now - phaseStart).toFloat() / phaseMs
                    if (t < 1f) {
                        along(drag.path, AgentPointerRules.dragEase(t))
                        return
                    }
                    along(drag.path, 1f)
                    heldDown = false
                    presses += longArrayOf(now, 160L)
                    finish()
                }
                Phase.HOLD -> {
                    if (now - phaseStart < phaseMs) return
                    heldDown = false
                    finish()
                }
            }
        }
    }

    private fun startGlide(x: Float, y: Float, now: Long) {
        gx0 = px
        gy0 = py
        gx1 = x
        gy1 = y
        val (cx, cy) = AgentPointerRules.arc(px, py, x, y, dp)
        gcx = cx
        gcy = cy
        phase = Phase.GLIDE
        phaseStart = now
        phaseMs = AgentPointerRules.glideMs(hypot(x - px, y - py), dp, hurry = queue.isNotEmpty())
    }

    /** At the step's place: its touch begins. */
    private fun arrived(now: Long) {
        val hurry = queue.isNotEmpty()
        phaseStart = now
        when (val s = step) {
            is Step.Tap -> if (s.long) {
                heldDown = true
                rings += Ring(s.x, s.y, now, AgentPointerRules.LONG_PRESS_MS + 260L, 6f * dp, 30f * dp)
                phase = Phase.HOLD
                phaseMs = if (hurry) 260L else AgentPointerRules.LONG_PRESS_MS
            } else {
                presses += longArrayOf(now, 240L)
                rings += Ring(s.x, s.y, now, AgentPointerRules.TAP_MS, 4f * dp, 24f * dp)
                phase = Phase.HOLD
                phaseMs = if (hurry) 70L else 160L
            }
            is Step.Type -> {
                val pulses = if (hurry) 1 else AgentPointerRules.KEY_PULSES
                for (k in 0 until pulses) {
                    val at = now + k * AgentPointerRules.KEY_PULSE_GAP_MS
                    presses += longArrayOf(at, 150L)
                    rings += Ring(s.x, s.y, at, 340L, 3f * dp, 14f * dp)
                }
                phase = Phase.HOLD
                phaseMs = pulses * AgentPointerRules.KEY_PULSE_GAP_MS
            }
            is Step.Drag -> {
                heldDown = true
                rings += Ring(s.x, s.y, now, 300L, 4f * dp, 16f * dp)
                phase = Phase.PRESS_DOWN
                phaseMs = if (hurry) 40L else 90L
            }
            is Step.Move, null -> finish()
        }
    }

    private fun finish() {
        step = null
        phase = Phase.IDLE
    }

    /** The point [f] of the way along [path] by length. */
    private fun along(path: FloatArray, f: Float) {
        val n = path.size / 2
        if (n < 2) return
        var total = 0f
        for (i in 1 until n) total += hypot(path[2 * i] - path[2 * i - 2], path[2 * i + 1] - path[2 * i - 1])
        var left = total * f.coerceIn(0f, 1f)
        for (i in 1 until n) {
            val ax = path[2 * i - 2]
            val ay = path[2 * i - 1]
            val bx = path[2 * i]
            val by = path[2 * i + 1]
            val len = hypot(bx - ax, by - ay)
            if (left <= len || i == n - 1) {
                val t = if (len <= 0f) 1f else (left / len).coerceIn(0f, 1f)
                px = ax + (bx - ax) * t
                py = ay + (by - ay) * t
                return
            }
            left -= len
        }
    }

    private fun remember(now: Long) {
        // The tail trails the pointer's body, not its tip.
        val bx = px + BODY_DX * dp
        val by = py + BODY_DY * dp
        var drop = 0
        while (drop < tailCount && now - tailT[drop] > AgentPointerRules.TAIL_MS) drop++
        if (drop > 0) {
            System.arraycopy(tailX, drop, tailX, 0, tailCount - drop)
            System.arraycopy(tailY, drop, tailY, 0, tailCount - drop)
            System.arraycopy(tailT, drop, tailT, 0, tailCount - drop)
            tailCount -= drop
        }
        if (tailCount > 0 && hypot(bx - tailX[tailCount - 1], by - tailY[tailCount - 1]) < 0.75f) return
        if (tailCount == TAIL_POINTS) {
            System.arraycopy(tailX, 1, tailX, 0, TAIL_POINTS - 1)
            System.arraycopy(tailY, 1, tailY, 0, TAIL_POINTS - 1)
            System.arraycopy(tailT, 1, tailT, 0, TAIL_POINTS - 1)
            tailCount--
        }
        tailX[tailCount] = bx
        tailY[tailCount] = by
        tailT[tailCount] = now
        tailCount++
    }

    private fun moving(now: Long): Boolean =
        phase != Phase.IDLE || queue.isNotEmpty() ||
            tailCount > 1 ||
            rings.any { now - it.start < it.life } ||
            presses.any { now - it[0] < it[1] } ||
            now - appearAt < APPEAR_MS ||
            now - colorAt < COLOR_MS ||
            kotlin.math.abs(heldScale - if (heldDown) HELD else 1f) > 0.002f ||
            kotlin.math.abs(lean) > 0.05f

    // ---- drawing --------------------------------------------------------------

    private fun currentColor(now: Long): Int {
        val t = ((now - colorAt).toFloat() / COLOR_MS).coerceIn(0f, 1f)
        if (t >= 1f) return color
        fun mix(shift: Int) = ((((colorFrom shr shift) and 0xFF) * (1f - t)) + (((color shr shift) and 0xFF) * t)).toInt()
        return Color.argb(255, mix(16), mix(8), mix(0))
    }

    private fun drawTail(canvas: Canvas, now: Long, c: Int) {
        val n = tailCount
        if (n < 2) return
        val maxW = 5.5f * dp
        tailPath.reset()
        // Left edge forward, then the right edge back: one tapered ribbon.
        for (side in 0..1) {
            val range = if (side == 0) 0 until n else (n - 1) downTo 0
            var first = true
            for (i in range) {
                val prev = max(0, i - 1)
                val next = min(n - 1, i + 1)
                var dx = tailX[next] - tailX[prev]
                var dy = tailY[next] - tailY[prev]
                val len = hypot(dx, dy)
                if (len < 1e-3f) {
                    dx = 1f
                    dy = 0f
                } else {
                    dx /= len
                    dy /= len
                }
                val fresh = (1f - (now - tailT[i]).toFloat() / AgentPointerRules.TAIL_MS).coerceIn(0f, 1f)
                val along = i.toFloat() / (n - 1)
                val w = maxW * along * fresh
                val sign = if (side == 0) 1f else -1f
                val ex = tailX[i] - dy * w * sign
                val ey = tailY[i] + dx * w * sign
                if (first && side == 0) tailPath.moveTo(ex, ey) else tailPath.lineTo(ex, ey)
                first = false
            }
        }
        tailPath.close()
        val light = AgentPointerRules.isLight(c)
        val glow = if (light) Color.argb(70, 0, 0, 0) else Color.argb(110, Color.red(c), Color.green(c), Color.blue(c))
        val core = Color.argb(215, Color.red(c), Color.green(c), Color.blue(c))
        val sx = tailX[0]
        val sy = tailY[0]
        val ex = tailX[n - 1]
        val ey = tailY[n - 1]
        // A soft glow a little wider, then the bright core.
        tailPaint.shader = LinearGradient(sx, sy, ex, ey, Color.TRANSPARENT, glow, Shader.TileMode.CLAMP)
        tailPaint.style = Paint.Style.STROKE
        tailPaint.strokeWidth = 2.5f * dp
        tailPaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(tailPath, tailPaint)
        tailPaint.shader = LinearGradient(sx, sy, ex, ey, Color.TRANSPARENT, core, Shader.TileMode.CLAMP)
        tailPaint.style = Paint.Style.FILL
        canvas.drawPath(tailPath, tailPaint)
        tailPaint.shader = null
    }

    private fun drawRings(canvas: Canvas, now: Long, c: Int) {
        if (rings.isEmpty()) return
        rings.removeAll { now - it.start >= it.life }
        val ringColor = if (AgentPointerRules.isLight(c)) RING_ON_LIGHT else c
        for (r in rings) {
            if (now < r.start) continue
            val (radius, strength) = AgentPointerRules.ring((now - r.start).toFloat() / r.life, r.from, r.to)
            ringFill.color = Color.argb((46 * strength).toInt(), Color.red(ringColor), Color.green(ringColor), Color.blue(ringColor))
            canvas.drawCircle(r.x, r.y, radius, ringFill)
            ringStroke.color = Color.argb((235 * strength).toInt(), Color.red(ringColor), Color.green(ringColor), Color.blue(ringColor))
            ringStroke.strokeWidth = (1f + 1.5f * strength) * dp
            canvas.drawCircle(r.x, r.y, radius, ringStroke)
        }
    }

    private fun drawPointer(canvas: Canvas, now: Long, c: Int) {
        presses.removeAll { now - it[0] >= it[1] }
        var press = 1f
        for (p in presses) if (now >= p[0]) press = AgentPointerRules.strongerPress(press, AgentPointerRules.pressScale(now - p[0], p[1]))
        val held = if (heldDown) HELD else 1f
        heldScale += (held - heldScale) * 0.35f
        if (kotlin.math.abs(heldScale - held) < 0.002f) heldScale = held
        var scale = AgentPointerRules.drawnScale(press, heldScale)
        val appear = ((now - appearAt).toFloat() / APPEAR_MS).coerceIn(0f, 1f)
        scale *= 0.55f + 0.45f * AgentPointerRules.ease(appear)
        // A slight lean into the motion, as a hand tilts the pointer.
        val target = if (tailCount >= 2) ((tailX[tailCount - 1] - tailX[0]) / dp * 0.045f).coerceIn(-9f, 9f) else 0f
        lean += (target - lean) * 0.22f
        if (kotlin.math.abs(lean) < 0.05f) lean = 0f
        val light = AgentPointerRules.isLight(c)
        edge.color = if (light) EDGE_ON_LIGHT else Color.WHITE
        fill.color = c
        canvas.save()
        canvas.translate(px, py)
        canvas.rotate(lean)
        canvas.scale(scale, scale)
        canvas.save()
        canvas.translate(0.6f * dp, 1.2f * dp)
        canvas.drawPath(pointer, shadow)
        canvas.restore()
        canvas.drawPath(pointer, edge)
        canvas.drawPath(pointer, fill)
        canvas.restore()
    }

    private companion object {
        const val TAIL_POINTS = 48
        const val MAX_WAITING = 4
        const val APPEAR_MS = 260L
        const val COLOR_MS = 260L
        /** The pointer's size while it holds a press or drags. */
        const val HELD = 0.84f
        /** The pointer's body, from its tip, in dp: where the tail attaches. */
        const val BODY_DX = 6f
        const val BODY_DY = 6.5f
        val EDGE_ON_LIGHT = Color.rgb(24, 24, 27)
        val RING_ON_LIGHT = Color.rgb(82, 82, 91)
    }
}

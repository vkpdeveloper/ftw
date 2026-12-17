package com.vkpdeveloper.ftw.link

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.AnimationUtils
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * What Show pointer draws ([AgentPointer]): a small pointer in the agent's
 * colour that glides along a soft arc to each place the agent acts, with a
 * tapering comet tail behind it. A tap dips it and sends out a ring, a long
 * press holds the ring, typing pulses, a swipe or scroll drags it along the
 * gesture's own path, and back, home, recents and the shade play as the
 * system gestures they stand for. For a screenshot it frames the screen like
 * a viewfinder and takes the shot back in; it reads down the screen, sends
 * out a window as an app opens, shows three still dots while the agent
 * waits, and draws the agent's marks, which stay under it.
 *
 * Everything is in screen pixels: the canvas is moved by the window's place
 * on the screen. Frames are asked for only while something moves; at rest it
 * draws once and stops. Main thread only.
 *
 * Steps play one after another. When the agent runs ahead of the drawing,
 * waiting steps are hurried and the ones that only show where the pointer
 * goes are dropped, so the pointer never lags far behind what the agent
 * does. Marks are never dropped.
 */
@SuppressLint("ViewConstructor")
internal class AgentPointerView(context: Context) : View(context) {
    /**
     * One thing the pointer does, in screen pixels. A caller that waits on it
     * sets [ready], completed when the real action should happen: true as the
     * pointer gets there (as the shade starts down, a back swipe lets go, a
     * mark is drawn), false when the step is dropped, so nothing waits on a
     * step that won't play.
     */
    sealed class Step {
        var ready: CompletableDeferred<Boolean>? = null
        /** Only shows where the pointer goes: the first to give way when the agent runs ahead. */
        open val ambient: Boolean = false
        /** Gives way when the agent runs ahead; marks never do. */
        open val droppable: Boolean = true

        class Tap(val x: Float, val y: Float, val long: Boolean) : Step()
        /** [pulses] key presses at (x, y), or where the pointer is when [x] is NaN (a key with no field to point at). */
        class Type(val x: Float, val y: Float, val pulses: Int) : Step()
        class Move(val x: Float, val y: Float) : Step() {
            override val ambient = true
        }
        /** A swipe or scroll along [path] (x, y pairs, two points or more): held [holdMs] at its start, then moved over [moveMs], as the gesture plays. */
        class Drag(val path: FloatArray, val holdMs: Long, val moveMs: Long) : Step()
        /** A `nav`, shown as the system gesture it stands for ([AgentPointerRules.navPath]). */
        class Nav(val nav: String) : Step()
        /** The viewfinder framing the screen, just before a screenshot. */
        class Shot : Step()
        /** Reading down the screen. */
        class Read : Step() {
            override val ambient = true
        }
        /** [mark] drawn with the pointer as its pen. */
        class Draw(val mark: AgentMark) : Step() {
            override val droppable = false
        }
    }

    private val dp = resources.displayMetrics.density

    // Where the pointer is drawn, in screen pixels.
    private var px = 0f
    private var py = 0f
    private var placed = false
    /** Where to start, until the view knows its size. */
    private var startAt: Pair<Float, Float>? = null
    // The window's corner on the screen; the canvas is moved by it.
    private var ox = 0f
    private var oy = 0f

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
    /** The line a drag or a system gesture follows, and how long its move takes. */
    private var path: FloatArray? = null
    private var dragMs = 0L

    private enum class Phase { IDLE, GLIDE, PRESS_DOWN, DRAG, HOLD, FRAME, READ, PEN }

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
    /** When an action last failed: the pointer shakes. */
    private var shakeAt = NEVER

    private var color = AgentPointerRules.DEFAULT_COLOR
    private var colorFrom = color
    private var colorAt = 0L

    /** A mark drawn and kept, [progress] of the way drawn; fading out since [fadeAt] once cleared or replaced. */
    private class Kept(val mark: AgentMark, val progress: Float, var fadeAt: Long = NEVER)
    private val kept = ArrayList<Kept>()
    /** How far the mark under the pen is drawn. */
    private var penProgress = 0f
    /** How far the pointer is held as a pen (0 to 1): a little smaller and more upright. */
    private var pen = 0f

    /** The viewfinder frames the screen, waiting for the shot. */
    private var framed = false
    /** When the shot came back to shrink into the pointer, and its small copy. */
    private var shotBackAt = NEVER
    private var thumb: Bitmap? = null
    /** How far the pointer has turned into the viewfinder (0 to 1): smaller while it frames. */
    private var camera = 0f

    // The reading sweep: its points ([AgentPointerRules.readPath]), when it began, when (and where) it was cut short, and when its last band is gone.
    private var readPath: FloatArray? = null
    private var readAt = 0L
    private var readCut = NEVER
    private var readCutX = 0f
    private var readUntil = 0L

    // A system gesture's look: which, its line, when it let go (NEVER while it plays) and when it began to hold.
    private var navKind = ""
    private var navLine: FloatArray? = null
    private var navEnd = NEVER
    private var navHeldAt = NEVER

    /** An app opening, from where the pointer was (NaN until its first frame places it). */
    private var launchAt = NEVER
    private var launchX = 0f
    private var launchY = 0f

    private var waitOn = false
    private var waitAt = 0L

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
    private val deco = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val decoLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val bracket = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        pathEffect = CornerPathEffect(4f * dp)
    }
    private val bracketShadow = Paint(bracket).apply { strokeWidth = 5f * dp }
    private val bracketPath = Path()
    private val chevron = Path()
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val thumbSrc = RectF()
    private val thumbMatrix = Matrix()
    private val rect = RectF()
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
        appearAt = AnimationUtils.currentAnimationTimeMillis()
        tailCount = 0
        postInvalidateOnAnimation()
    }

    /** Starts at ([x], [y]) in screen pixels, where it was when it last stepped aside. */
    fun placeAt(x: Float, y: Float) {
        startAt = x to y
        placed = false
    }

    /** Where the pointer is, in screen pixels; null before it has a place. */
    fun screenPosition(): Pair<Float, Float>? = if (placed) px to py else startAt

    /** Once the view has a size: where it was asked to start, kept on the screen, or low in the middle. */
    private fun place() {
        if (width == 0 || height == 0) return
        val at = startAt
        px = (at?.first ?: (ox + width / 2f)).coerceIn(ox, ox + width)
        py = (at?.second ?: (oy + height * 0.62f)).coerceIn(oy, oy + height)
        placed = true
        startAt = null
    }

    /** Plays [next] after the steps before it. */
    fun play(next: Step) {
        // Keep up: steps that only show where the pointer goes give way first, then the oldest of the rest.
        if (queued() >= MAX_WAITING) drop { it.ambient }
        while (queued() >= MAX_WAITING) {
            val first = queue.first { it.droppable }
            queue.remove(first)
            first.ready?.complete(false)
        }
        queue.addLast(next)
        postInvalidateOnAnimation()
    }

    /** Steps waiting that could give way. */
    private fun queued(): Int = queue.count { it.droppable }

    /** Takes the queued steps that match [which] out, telling anyone waiting on them to go ahead. */
    private inline fun drop(which: (Step) -> Boolean) {
        val each = queue.iterator()
        while (each.hasNext()) {
            val s = each.next()
            if (which(s)) {
                each.remove()
                s.ready?.complete(false)
            }
        }
    }

    /** Forgets everything not yet played and every mark, as when the agent stops or steps aside. */
    fun clear() {
        for (s in queue) s.ready?.complete(false)
        queue.clear()
        finish(ok = false)
        heldDown = false
        presses.clear()
        rings.clear()
        kept.clear()
        framed = false
        shotBackAt = NEVER
        thumb = null
        thumbPaint.shader = null
        readPath = null
        navLine = null
        launchAt = NEVER
        shakeAt = NEVER
    }

    /** Keeps [mark] drawn; past [MAX_KEPT] the oldest fades, so an agent that only draws can't slow every frame. */
    private fun keep(mark: AgentMark) {
        kept += Kept(mark, 1f)
        val standing = kept.filter { it.fadeAt == NEVER }
        if (standing.size > MAX_KEPT) standing.first().fadeAt = AnimationUtils.currentAnimationTimeMillis()
    }

    /** The marks fade away; marks still to be drawn are not. */
    fun clearMarks() {
        val now = AnimationUtils.currentAnimationTimeMillis()
        for (k in kept) if (k.fadeAt == NEVER) k.fadeAt = now
        drop { it is Step.Draw }
        val s = step
        if (s is Step.Draw) {
            if (phase == Phase.PEN) kept += Kept(s.mark, penProgress, now)
            finish(ok = false)
        }
        postInvalidateOnAnimation()
    }

    /**
     * The screenshot is taken: a soft flash, and [shot] (a small copy, or
     * null when there is none) shrinks back into the pointer as the
     * viewfinder closes in on it.
     */
    fun shown(shot: Bitmap?) {
        drop { it is Step.Shot }
        if (step is Step.Shot) finish()
        val now = AnimationUtils.currentAnimationTimeMillis()
        framed = false
        shotBackAt = now
        thumb = shot
        thumbPaint.shader = shot?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        // A small gulp as it lands.
        presses += longArrayOf(now + AgentPointerRules.SHOT_BACK_MS - 90L, 240L)
        postInvalidateOnAnimation()
    }

    /** An app opens: the pointer presses, and a window grows out of it to fill the screen, as an app opens from its icon. */
    fun launch() {
        val now = AnimationUtils.currentAnimationTimeMillis()
        launchAt = now
        launchX = Float.NaN
        presses += longArrayOf(now, 240L)
        postInvalidateOnAnimation()
    }

    /** An action failed: the pointer shakes its head where it is. */
    fun shake() {
        shakeAt = AnimationUtils.currentAnimationTimeMillis()
        postInvalidateOnAnimation()
    }

    /** The agent waits ([on]): three still dots beside the pointer, until it goes on. */
    fun waiting(on: Boolean) {
        if (on == waitOn) return
        waitOn = on
        waitAt = AnimationUtils.currentAnimationTimeMillis()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(location)
        ox = location[0].toFloat()
        oy = location[1].toFloat()
        if (!placed) place()
        if (!placed) return
        val now = AnimationUtils.currentAnimationTimeMillis()
        advance(now)
        remember(now)
        val c = currentColor(now)
        val accent = if (AgentPointerRules.isLight(c)) RING_ON_LIGHT else c
        canvas.save()
        canvas.translate(-ox, -oy)
        drawMarks(canvas, now, c)
        drawRead(canvas, now, accent)
        drawNav(canvas, now, accent)
        drawLaunch(canvas, now, accent)
        drawShot(canvas, now, accent)
        drawTail(canvas, now, c)
        drawRings(canvas, now, c)
        drawPointer(canvas, now, c)
        drawWaiting(canvas, now, c)
        canvas.restore()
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
                    begin(next, now)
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
                    phase = Phase.DRAG
                    phaseStart = now
                    phaseMs = dragMs
                }
                Phase.DRAG -> {
                    val line = path ?: return finish()
                    val t = (now - phaseStart).toFloat() / phaseMs
                    if (t < 1f) {
                        along(line, AgentPointerRules.dragEase(t))
                        return
                    }
                    along(line, 1f)
                    val s = step
                    val hold = if (s is Step.Nav) AgentPointerRules.navHoldMs(s.nav) else 0L
                    if (hold > 0L) {
                        rings += Ring(px, py, now, hold + 260L, 6f * dp, 30f * dp)
                        navHeldAt = now
                        phase = Phase.HOLD
                        phaseStart = now
                        phaseMs = hold
                    } else {
                        letGo(now)
                    }
                }
                Phase.HOLD -> {
                    if (now - phaseStart < phaseMs) return
                    if (step is Step.Nav) letGo(now) else finish()
                    heldDown = false
                }
                Phase.FRAME -> {
                    if (now - phaseStart < phaseMs) return
                    framed = true
                    finish()
                }
                Phase.READ -> {
                    val points = readPath ?: return finish()
                    val e = now - phaseStart
                    if (e < READ_MS && queue.isEmpty()) {
                        val (k, f) = AgentPointerRules.partAt(AgentPointerRules.READ_PARTS, e)
                        // Lines are read at an even pace; the hops between them are quick and settle.
                        val g = if (k % 2 == 1) AgentPointerRules.dragEase(f) else AgentPointerRules.ease(f)
                        px = lerp(points[2 * k], points[2 * k + 2], g)
                        py = lerp(points[2 * k + 1], points[2 * k + 3], g)
                        return
                    }
                    if (e >= READ_MS) {
                        px = points[points.size - 2]
                        py = points[points.size - 1]
                    } else {
                        // Something real comes next: the reading gives way to it.
                        readCut = now
                        readCutX = px
                        readUntil = now + READ_FADE_MS
                    }
                    finish()
                }
                Phase.PEN -> {
                    val s = step as? Step.Draw ?: return finish()
                    val t = if (phaseMs <= 0L) 1f else ((now - phaseStart).toFloat() / phaseMs).coerceAtMost(1f)
                    penProgress = AgentPointerRules.dragEase(t)
                    along(s.mark.pen, penProgress)
                    if (t < 1f) return
                    keep(s.mark)
                    finish()
                }
            }
        }
    }

    /** A step starts: most glide to where they act; the viewfinder and the reading start from where the pointer is. */
    private fun begin(s: Step, now: Long) {
        when (s) {
            is Step.Tap -> startGlide(s.x, s.y, now)
            is Step.Type -> if (s.x.isNaN()) startGlide(px, py, now) else startGlide(s.x, s.y, now)
            is Step.Move -> startGlide(s.x, s.y, now)
            is Step.Drag -> {
                path = s.path
                startGlide(s.path[0], s.path[1], now)
            }
            is Step.Nav -> {
                val line = AgentPointerRules.navPath(s.nav, ox, oy, ox + width, oy + height, px, py, dp)
                path = line
                startGlide(line[0], line[1], now)
            }
            is Step.Draw -> startGlide(s.mark.pen[0], s.mark.pen[1], now)
            is Step.Shot -> {
                phase = Phase.FRAME
                phaseStart = now
                phaseMs = AgentPointerRules.SHOT_FRAME_MS
            }
            is Step.Read -> {
                readPath = AgentPointerRules.readPath(px, py, ox, oy, ox + width, oy + height)
                readAt = now
                readCut = NEVER
                readUntil = now + READ_MS + READ_FADE_MS
                phase = Phase.READ
                phaseStart = now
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
        phaseMs = AgentPointerRules.glideMs(hypot(x - px, y - py), dp, hurry = hurry())
    }

    /** Steps that could give way wait behind this one: it goes quicker. */
    private fun hurry(): Boolean = queue.any { it.droppable }

    /** At the step's place: its touch begins, and the caller acts with it. */
    private fun arrived(now: Long) {
        val hurry = hurry()
        phaseStart = now
        when (val s = step) {
            is Step.Tap -> {
                signal()
                if (s.long) {
                    heldDown = true
                    rings += Ring(px, py, now, AgentPointerRules.LONG_PRESS_MS + 260L, 6f * dp, 30f * dp)
                    phase = Phase.HOLD
                    phaseMs = if (hurry) 260L else AgentPointerRules.LONG_PRESS_MS
                } else {
                    presses += longArrayOf(now, 240L)
                    rings += Ring(px, py, now, AgentPointerRules.TAP_MS, 4f * dp, 24f * dp)
                    phase = Phase.HOLD
                    phaseMs = if (hurry) 70L else 160L
                }
            }
            is Step.Type -> {
                signal()
                // One key reads a little stronger than each key of typing.
                val key = s.pulses == 1
                val pulses = if (hurry) 1 else s.pulses
                for (k in 0 until pulses) {
                    val at = now + k * AgentPointerRules.KEY_PULSE_GAP_MS
                    presses += longArrayOf(at, if (key) 190L else 150L)
                    rings += Ring(px, py, at, 340L, 3f * dp, if (key) 20f * dp else 14f * dp)
                }
                phase = Phase.HOLD
                phaseMs = pulses * AgentPointerRules.KEY_PULSE_GAP_MS
            }
            is Step.Drag -> {
                signal()
                heldDown = true
                rings += Ring(px, py, now, 300L, 4f * dp, 16f * dp)
                if (s.holdMs >= LinkControl.HOLD_MS) rings += Ring(px, py, now, s.holdMs + 260L, 6f * dp, 30f * dp)
                phase = Phase.PRESS_DOWN
                phaseMs = s.holdMs
                dragMs = s.moveMs.coerceIn(DRAG_MIN_MS, DRAG_MAX_MS)
            }
            is Step.Nav -> {
                // The shade follows the finger down from the start; back, home and recents go as it lets go.
                if (AgentPointerRules.navFiresAtStart(s.nav)) signal()
                heldDown = true
                rings += Ring(px, py, now, 300L, 4f * dp, 16f * dp)
                navKind = s.nav
                navLine = path
                navEnd = NEVER
                navHeldAt = NEVER
                phase = Phase.PRESS_DOWN
                phaseMs = AgentPointerRules.NAV_DOWN_MS
                dragMs = AgentPointerRules.navMs(s.nav)
            }
            is Step.Draw -> {
                // A mark with the same id as a kept one takes its place, as a new spotlight does the last.
                for (k in kept) if (k.fadeAt == NEVER && s.mark.replaces(k.mark)) k.fadeAt = now
                // A badge, tick or cross is stamped on.
                if (s.mark.ink is AgentMark.Ink.Disc) presses += longArrayOf(now, 240L)
                penProgress = 0f
                phase = Phase.PEN
                phaseMs = s.mark.drawMs.coerceIn(0L, AgentPointerRules.PEN_MAX_MS)
            }
            is Step.Move, is Step.Shot, is Step.Read, null -> finish()
        }
    }

    /** The caller acts now. */
    private fun signal() {
        step?.ready?.complete(true)
    }

    /** The finger lifts at the end of a drag or a system gesture. */
    private fun letGo(now: Long) {
        heldDown = false
        presses += longArrayOf(now, 160L)
        if (step is Step.Nav) navEnd = now
        finish()
    }

    /** The step is over; anyone still waiting on it goes ahead ([ok] false: it was cut off). */
    private fun finish(ok: Boolean = true) {
        step?.ready?.complete(ok)
        step = null
        phase = Phase.IDLE
    }

    /** The point [f] of the way along [line] by length. */
    private fun along(line: FloatArray, f: Float) {
        val n = line.size / 2
        if (n < 2) return
        var total = 0f
        for (i in 1 until n) total += hypot(line[2 * i] - line[2 * i - 2], line[2 * i + 1] - line[2 * i - 1])
        var left = total * f.coerceIn(0f, 1f)
        for (i in 1 until n) {
            val ax = line[2 * i - 2]
            val ay = line[2 * i - 1]
            val bx = line[2 * i]
            val by = line[2 * i + 1]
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

    private fun penGoal(): Float = if (step is Step.Draw) 1f else 0f

    private fun cameraGoal(now: Long): Float {
        val back = shotBackAt != NEVER && now - shotBackAt < AgentPointerRules.SHOT_BACK_MS * 3 / 4
        return if (phase == Phase.FRAME || framed || back) 1f else 0f
    }

    private fun moving(now: Long): Boolean =
        phase != Phase.IDLE || queue.isNotEmpty() ||
            tailCount > 1 ||
            rings.any { now - it.start < it.life } ||
            presses.any { now - it[0] < it[1] } ||
            now - appearAt < APPEAR_MS ||
            now - colorAt < COLOR_MS ||
            abs(heldScale - if (heldDown) HELD else 1f) > 0.002f ||
            abs(lean) > 0.05f ||
            abs(pen - penGoal()) > 0.002f ||
            abs(camera - cameraGoal(now)) > 0.002f ||
            kept.any { it.fadeAt != NEVER } ||
            (shakeAt != NEVER && now - shakeAt < AgentPointerRules.SHAKE_MS) ||
            readPath != null || navLine != null || launchAt != NEVER || shotBackAt != NEVER ||
            now - waitAt < max(DOTS_IN_MS, DOTS_OUT_MS)

    // ---- drawing --------------------------------------------------------------

    private fun currentColor(now: Long): Int {
        val t = ((now - colorAt).toFloat() / COLOR_MS).coerceIn(0f, 1f)
        if (t >= 1f) return color
        fun mix(shift: Int) = ((((colorFrom shr shift) and 0xFF) * (1f - t)) + (((color shr shift) and 0xFF) * t)).toInt()
        return Color.argb(255, mix(16), mix(8), mix(0))
    }

    /**
     * Kept marks, then the one under the pen: all under the pointer. A
     * spotlight's dimming goes first, so the marks drawn on it stay bright.
     */
    private fun drawMarks(canvas: Canvas, now: Long, c: Int) {
        kept.removeAll { it.fadeAt != NEVER && now - it.fadeAt >= AgentPointerRules.FADE_MS }
        val drawing = (step as? Step.Draw)?.mark?.takeIf { phase == Phase.PEN }
        for (dims in booleanArrayOf(true, false)) {
            for (k in kept) {
                if (k.mark.dims != dims) continue
                val alpha = if (k.fadeAt == NEVER) 1f else 1f - (now - k.fadeAt).toFloat() / AgentPointerRules.FADE_MS
                k.mark.draw(canvas, k.progress, c, alpha)
            }
            if (drawing != null && drawing.dims == dims) drawing.draw(canvas, penProgress, c, 1f)
        }
    }

    /** A faint band in the agent's colour follows the pointer along each line it reads, and fades behind it. */
    private fun drawRead(canvas: Canvas, now: Long, accent: Int) {
        val points = readPath ?: return
        if (now >= readUntil) {
            readPath = null
            return
        }
        val parts = AgentPointerRules.READ_PARTS
        val half = 10f * dp
        var start = readAt
        for (k in parts.indices) {
            val end = start + parts[k]
            // Odd parts read a line, from point k to point k + 1.
            if (k % 2 == 1 && min(now, readCut) >= start) {
                val stop = min(end, readCut)
                val x = when {
                    now < stop -> px
                    readCut < end -> readCutX
                    else -> points[2 * k + 2]
                }
                val alpha = if (now < stop) 1f else 1f - (now - stop).toFloat() / READ_FADE_MS
                if (alpha > 0f) {
                    val sx = points[2 * k]
                    val y = points[2 * k + 1]
                    rect.set(sx - 6f * dp, y - half, max(x, sx) + 6f * dp, y + half)
                    deco.color = faded(accent, 0.16f * alpha)
                    canvas.drawRoundRect(rect, half, half, deco)
                }
            }
            start = end
        }
    }

    /**
     * The system gesture under way, and its fade once it lets go: back's
     * arrow at the edge, the gesture bar for home and recents (with recents'
     * cards while it holds), the shade pulled down from the top.
     */
    private fun drawNav(canvas: Canvas, now: Long, accent: Int) {
        val line = navLine ?: return
        if (navEnd == NEVER && step !is Step.Nav) navEnd = now
        val env = if (navEnd == NEVER) 1f else 1f - (now - navEnd).toFloat() / NAV_FADE_MS
        if (env <= 0f) {
            navLine = null
            return
        }
        val playing = navEnd == NEVER
        val x0 = line[0]
        val y0 = line[1]
        val x1 = line[2]
        val y1 = line[3]
        val length = max(1f, hypot(x1 - x0, y1 - y0))
        val f = if (playing) (hypot(px - x0, py - y0) / length).coerceIn(0f, 1f) else 1f
        when (navKind) {
            "back" -> {
                val dir = if (x1 >= x0) 1f else -1f
                val r = (8f + 9f * f) * dp * (0.75f + 0.25f * env)
                val cx = x0 + dir * (6f + 22f * f) * dp
                deco.color = faded(accent, 0.92f * env)
                canvas.drawCircle(cx, y0, r, deco)
                // The arrow points back toward the edge, as the system's does.
                val a = r * 0.4f
                chevron.rewind()
                chevron.moveTo(cx + dir * a * 0.5f, y0 - a)
                chevron.lineTo(cx - dir * a * 0.5f, y0)
                chevron.lineTo(cx + dir * a * 0.5f, y0 + a)
                decoLine.color = faded(Color.WHITE, env)
                decoLine.strokeWidth = 2.2f * dp
                canvas.drawPath(chevron, decoLine)
            }
            "home", "recents" -> {
                rect.set(x0 - 22f * dp, y0 - 2.5f * dp, x0 + 22f * dp, y0 + 2.5f * dp)
                deco.color = faded(accent, 0.9f * env)
                canvas.drawRoundRect(rect, 2.5f * dp, 2.5f * dp, deco)
                if (navKind == "recents" && navHeldAt != NEVER) drawCards(canvas, now, x1, y1, env, accent)
            }
            else -> drawShade(canvas, if (playing) max(py, y0) else y1, x0, env, accent)
        }
    }

    /** Recents' cards, coming up over the place the swipe holds. */
    private fun drawCards(canvas: Canvas, now: Long, x: Float, y: Float, env: Float, accent: Int) {
        val a = env * AgentPointerRules.ease(((now - navHeldAt).toFloat() / 200f).coerceIn(0f, 1f))
        if (a <= 0f) return
        val grow = 0.85f + 0.15f * a
        val w = 34f * dp * grow
        val h = 60f * dp * grow
        val cy = y - 26f * dp - h / 2f
        decoLine.strokeWidth = 1.6f * dp
        for (i in -1..1) {
            val side = if (i == 0) 1f else 0.6f
            val cx = x + i * (w + 10f * dp)
            rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
            deco.color = faded(accent, 0.14f * a * side)
            canvas.drawRoundRect(rect, 7f * dp, 7f * dp, deco)
            decoLine.color = faded(accent, 0.8f * a * side)
            canvas.drawRoundRect(rect, 7f * dp, 7f * dp, decoLine)
        }
    }

    /** The shade down to [edgeY], with a hint of what it holds: notifications' rows, or quick settings' round tiles. */
    private fun drawShade(canvas: Canvas, edgeY: Float, x: Float, env: Float, accent: Int) {
        val l = ox
        val r = ox + width
        val w = r - l
        deco.color = faded(accent, 0.08f * env)
        canvas.drawRect(l, oy, r, edgeY, deco)
        decoLine.color = faded(accent, 0.6f * env)
        decoLine.strokeWidth = 2f * dp
        canvas.drawLine(l + w * 0.08f, edgeY, r - w * 0.08f, edgeY, decoLine)
        rect.set(x - 14f * dp, edgeY - 10f * dp, x + 14f * dp, edgeY - 6f * dp)
        deco.color = faded(accent, 0.9f * env)
        canvas.drawRoundRect(rect, 2f * dp, 2f * dp, deco)
        if (edgeY - oy < 80f * dp) return
        deco.color = faded(accent, 0.2f * env)
        if (navKind == "quick_settings") {
            for (i in 1..4) canvas.drawCircle(l + w * 0.2f * i, edgeY - 38f * dp, 9f * dp, deco)
        } else {
            for ((i, part) in floatArrayOf(0.62f, 0.46f).withIndex()) {
                val y = edgeY - (30f + 18f * i) * dp
                rect.set(l + w * 0.12f, y - 4.5f * dp, l + w * (0.12f + part), y + 4.5f * dp)
                canvas.drawRoundRect(rect, 4.5f * dp, 4.5f * dp, deco)
            }
        }
    }

    /** A rounded window grows from the pointer to fill the screen, fading as it goes. */
    private fun drawLaunch(canvas: Canvas, now: Long, accent: Int) {
        if (launchAt == NEVER) return
        val e = now - launchAt
        if (e >= LAUNCH_MS) {
            launchAt = NEVER
            return
        }
        if (launchX.isNaN()) {
            launchX = px
            launchY = py
        }
        val q = e.toFloat() / LAUNCH_MS
        val g = AgentPointerRules.cubicBezier(0.2f, 0f, 0f, 1f, q)
        val half = 22f * dp
        rect.set(
            lerp(launchX - half, ox, g),
            lerp(launchY - half, oy, g),
            lerp(launchX + half, ox + width, g),
            lerp(launchY + half, oy + height, g),
        )
        val radius = lerp(12f, 28f, g) * dp
        val fade = 1f - q
        deco.color = faded(accent, 0.1f * fade * fade)
        canvas.drawRoundRect(rect, radius, radius, deco)
        decoLine.color = faded(accent, 0.85f * fade)
        decoLine.strokeWidth = 2f * dp
        canvas.drawRoundRect(rect, radius, radius, decoLine)
    }

    /**
     * The viewfinder: its corners grow out of the pointer to frame the
     * screen; after the shot, a soft flash, and the shot shrinks back into
     * the pointer with the corners closing in around it.
     */
    private fun drawShot(canvas: Canvas, now: Long, accent: Int) {
        val inset = 18f * dp
        val fl = ox + inset
        val ft = oy + inset
        val fr = ox + width - inset
        val fb = oy + height - inset
        val bx = px + BODY_DX * dp
        val by = py + BODY_DY * dp
        if (phase == Phase.FRAME) {
            val t = ((now - phaseStart).toFloat() / phaseMs).coerceIn(0f, 1f)
            val q = AgentPointerRules.ease(t)
            val s = 9f * dp
            drawBrackets(canvas, lerp(bx - s, fl, q), lerp(by - s, ft, q), lerp(bx + s, fr, q), lerp(by + s, fb, q), lerp(5f, 26f, q) * dp, min(1f, t * 4f), accent)
        } else if (framed) {
            drawBrackets(canvas, fl, ft, fr, fb, 26f * dp, 1f, accent)
        }
        if (shotBackAt == NEVER) return
        val e = now - shotBackAt
        if (e >= AgentPointerRules.SHOT_BACK_MS) {
            shotBackAt = NEVER
            thumb = null
            thumbPaint.shader = null
            return
        }
        val shot = thumb
        if (shot != null && e < FLASH_MS) {
            val f = 1f - e.toFloat() / FLASH_MS
            deco.color = faded(Color.WHITE, 0.32f * f * f)
            canvas.drawRect(ox, oy, ox + width, oy + height, deco)
        }
        val s = AgentPointerRules.cubicBezier(0.6f, 0f, 0.25f, 1f, ((e - 60f) / (AgentPointerRules.SHOT_BACK_MS - 60f)).coerceIn(0f, 1f))
        // It lands in the pointer's body, keeping the screen's shape.
        val hw = 5f * dp
        val hh = hw * (fb - ft) / max(1f, fr - fl)
        val l = lerp(fl, bx - hw, s)
        val t = lerp(ft, by - hh, s)
        val r = lerp(fr, bx + hw, s)
        val b = lerp(fb, by + hh, s)
        if (shot != null) {
            val gap = 4f * dp * (1f - s)
            drawThumb(canvas, shot, l + gap, t + gap, r - gap, b - gap, lerp(16f, 3f, s) * dp, 1f - smooth(0.7f, 1f, s))
        }
        drawBrackets(canvas, l, t, r, b, lerp(26f, 4f, s) * dp, 1f - smooth(0.82f, 1f, s), accent)
    }

    /** The viewfinder's four corners on (l, t, r, b), each [arm] long. */
    private fun drawBrackets(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, arm: Float, alpha: Float, accent: Int) {
        if (alpha <= 0f) return
        val a = min(arm, min(r - l, b - t) / 2f)
        bracketPath.rewind()
        bracketPath.moveTo(l, t + a)
        bracketPath.lineTo(l, t)
        bracketPath.lineTo(l + a, t)
        bracketPath.moveTo(r - a, t)
        bracketPath.lineTo(r, t)
        bracketPath.lineTo(r, t + a)
        bracketPath.moveTo(r, b - a)
        bracketPath.lineTo(r, b)
        bracketPath.lineTo(r - a, b)
        bracketPath.moveTo(l + a, b)
        bracketPath.lineTo(l, b)
        bracketPath.lineTo(l, b - a)
        bracketShadow.color = Color.argb((70 * alpha).toInt(), 0, 0, 0)
        canvas.drawPath(bracketPath, bracketShadow)
        bracket.color = faded(accent, alpha)
        canvas.drawPath(bracketPath, bracket)
    }

    /** The small copy of the shot, stretched over (l, t, r, b) with round corners and a light edge. */
    private fun drawThumb(canvas: Canvas, shot: Bitmap, l: Float, t: Float, r: Float, b: Float, radius: Float, alpha: Float) {
        if (alpha <= 0f || r <= l || b <= t) return
        val shader = thumbPaint.shader ?: return
        rect.set(l, t, r, b)
        thumbSrc.set(0f, 0f, shot.width.toFloat(), shot.height.toFloat())
        thumbMatrix.setRectToRect(thumbSrc, rect, Matrix.ScaleToFit.FILL)
        shader.setLocalMatrix(thumbMatrix)
        decoLine.color = Color.argb((50 * alpha).toInt(), 0, 0, 0)
        decoLine.strokeWidth = 3f * dp
        canvas.drawRoundRect(rect, radius, radius, decoLine)
        thumbPaint.alpha = (255 * alpha).toInt()
        canvas.drawRoundRect(rect, radius, radius, thumbPaint)
        decoLine.color = faded(Color.WHITE, 0.9f * alpha)
        decoLine.strokeWidth = 1.5f * dp
        canvas.drawRoundRect(rect, radius, radius, decoLine)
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
        heldScale = settle(heldScale, held, 0.35f)
        pen = settle(pen, penGoal(), 0.3f)
        camera = settle(camera, cameraGoal(now), 0.3f)
        var scale = AgentPointerRules.drawnScale(press, heldScale) * (1f - PEN_SHRINK * pen) * (1f - CAMERA_SHRINK * camera)
        val appear = ((now - appearAt).toFloat() / APPEAR_MS).coerceIn(0f, 1f)
        scale *= 0.55f + 0.45f * AgentPointerRules.ease(appear)
        // A slight lean into the motion, as a hand tilts the pointer; held as a pen, it stands a little more upright.
        val target = if (tailCount >= 2) ((tailX[tailCount - 1] - tailX[0]) / dp * 0.045f).coerceIn(-9f, 9f) else 0f
        lean += (target - lean) * 0.22f
        if (abs(lean) < 0.05f) lean = 0f
        val light = AgentPointerRules.isLight(c)
        edge.color = if (light) EDGE_ON_LIGHT else Color.WHITE
        fill.color = c
        // A shake moves only the drawing: the pointer is still where it is.
        val x = px + if (shakeAt == NEVER) 0f else AgentPointerRules.shakeOffset(now - shakeAt) * dp
        canvas.save()
        canvas.translate(x, py)
        canvas.rotate(lean * (1f - pen) + PEN_TILT * pen)
        canvas.scale(scale, scale)
        canvas.save()
        canvas.translate(0.6f * dp, 1.2f * dp)
        canvas.drawPath(pointer, shadow)
        canvas.restore()
        canvas.drawPath(pointer, edge)
        canvas.drawPath(pointer, fill)
        canvas.restore()
        if (pen > 0.01f) {
            // The pen's tip, in the mark's ink.
            val ink = (step as? Step.Draw)?.mark?.color ?: c
            deco.color = edge.color
            canvas.drawCircle(x, py, 3.6f * dp * pen, deco)
            deco.color = ink
            canvas.drawCircle(x, py, 2.4f * dp * pen, deco)
        }
    }

    /** Three still dots in a small bubble beside the pointer; they grow in and fade out, and never move on their own. */
    private fun drawWaiting(canvas: Canvas, now: Long, c: Int) {
        val e = (now - waitAt).toFloat()
        val a = if (waitOn) AgentPointerRules.ease(min(1f, e / DOTS_IN_MS)) else 1f - min(1f, e / DOTS_OUT_MS)
        if (a <= 0f) return
        val light = AgentPointerRules.isLight(c)
        val on = if (light) EDGE_ON_LIGHT else Color.WHITE
        val cx = px + 30f * dp
        val cy = py + 21f * dp
        val grow = 0.6f + 0.4f * a
        canvas.save()
        canvas.scale(grow, grow, px + 16f * dp, py + 14f * dp)
        rect.set(cx - 13f * dp, cy - 6.5f * dp, cx + 13f * dp, cy + 6.5f * dp)
        deco.color = faded(c, a)
        canvas.drawRoundRect(rect, 6.5f * dp, 6.5f * dp, deco)
        decoLine.color = faded(on, a)
        decoLine.strokeWidth = 1.5f * dp
        canvas.drawRoundRect(rect, 6.5f * dp, 6.5f * dp, decoLine)
        deco.color = faded(on, a)
        for (i in -1..1) canvas.drawCircle(cx + i * 6f * dp, cy, 1.8f * dp, deco)
        canvas.restore()
    }

    private companion object {
        const val TAIL_POINTS = 48
        const val MAX_KEPT = 48
        const val MAX_WAITING = 4
        const val APPEAR_MS = 260L
        const val COLOR_MS = 260L
        /** The pointer's size while it holds a press or drags. */
        const val HELD = 0.84f
        /** The pointer's body, from its tip, in dp: where the tail attaches. */
        const val BODY_DX = 6f
        const val BODY_DY = 6.5f
        /** A drag shows for at least this long, so a flick is seen, and at most this long. */
        const val DRAG_MIN_MS = 80L
        const val DRAG_MAX_MS = 5_000L
        val READ_MS = AgentPointerRules.READ_PARTS.sum()
        const val READ_FADE_MS = 240L
        const val NAV_FADE_MS = 200L
        const val LAUNCH_MS = 440L
        const val FLASH_MS = 180L
        const val DOTS_IN_MS = 180L
        const val DOTS_OUT_MS = 140L
        /** Held as a pen: this much smaller and this many degrees more upright. */
        const val PEN_SHRINK = 0.14f
        const val PEN_TILT = 16f
        /** Turned into the viewfinder: this much smaller. */
        const val CAMERA_SHRINK = 0.3f
        /** A time that hasn't come: not started, not cut, not fading. */
        const val NEVER = Long.MAX_VALUE
        val EDGE_ON_LIGHT = Color.rgb(24, 24, 27)
        val RING_ON_LIGHT = Color.rgb(82, 82, 91)

        fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

        /** 0 below [from], 1 above [to], smooth between. */
        fun smooth(from: Float, to: Float, x: Float): Float {
            val t = ((x - from) / (to - from)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        /** [value] eased toward [goal] by [rate] a frame, and on it once close. */
        fun settle(value: Float, goal: Float, rate: Float): Float {
            val next = value + (goal - value) * rate
            return if (abs(goal - next) < 0.002f) goal else next
        }

        /** [color] at [alpha] (0 to 1). */
        fun faded(color: Int, alpha: Float): Int = (color and 0xFFFFFF) or ((255f * alpha.coerceIn(0f, 1f)).toInt() shl 24)
    }
}

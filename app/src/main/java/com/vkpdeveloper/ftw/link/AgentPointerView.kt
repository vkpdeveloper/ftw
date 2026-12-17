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
 * colour that flies along one soft arc to each place the agent acts, quick
 * in flight and slowing near the target, with a slight overshoot that
 * settles, and a tapering comet tail behind it. A reticle closes on what it
 * is about to tap; a tap dips it and sends out a ring, a long press fills a
 * ring for as long as it holds, typing parks it at the field's start with a
 * blinking caret, a swipe or scroll drags it along the gesture's own path at
 * the gesture's own pace and leaves a fading trail (a scroll also shows an
 * arrow at the edge it goes toward), a drag grips, moves and lets go with a
 * small settle, and a pinch shows two pointers. Going back for the next
 * flick of a wheel or the next scroll is a lift, with no tail, so repeated
 * drags never draw a zigzag. Back, home, recents and the shade play as the
 * system gestures they stand for. For a screenshot it frames the screen like
 * a viewfinder and takes the shot back in; a scan line sweeps down while the
 * agent reads; an app or action opened directly flies out along a dotted
 * arc; a miss shakes its head; a confirmed result pops a check; a slow
 * breathing halo shows a wait or a screen loading; copied text rides it as a
 * chip; at the person's turn it waits by the notification as a hand. Idle,
 * it moves to a corner and fades; when the person touches the screen it
 * fades back. It draws the agent's marks, which stay under it. With Remove
 * animations on, it jumps instead of flying and its effects hold still.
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

        /**
         * A tap at (x, y) on [box] (the target's bounds; none for a bare
         * point), or a long press held [holdMs]. [paste]: it pastes, so
         * carried text drops in.
         */
        class Tap(
            val x: Float,
            val y: Float,
            val long: Boolean,
            val box: RectF? = null,
            val holdMs: Long = AgentPointerRules.LONG_PRESS_MS,
            val paste: Boolean = false,
        ) : Step()
        /**
         * [pulses] key presses at (x, y), or where the pointer is when [x] is
         * NaN (a key with no field to point at). With the field's [box], the
         * pointer parks at its start, where text goes in, and a caret blinks
         * there; [text] is what goes in, so carried text that matches drops in.
         */
        class Type(val x: Float, val y: Float, val pulses: Int, val box: RectF? = null, val text: String? = null) : Step()
        class Move(val x: Float, val y: Float) : Step() {
            override val ambient = true
        }
        /**
         * A swipe or scroll along [path] (x, y pairs, two points or more):
         * held [holdMs] at its start, then moved over [moveMs], as the
         * gesture plays. [real]: a gesture the phone plays with it, shown at
         * its own even pace; else a grab and slide of a control set directly.
         * [scroll]: the way a scroll goes (down shows what's further down),
         * for the arrow at that edge.
         */
        class Drag(val path: FloatArray, val holdMs: Long, val moveMs: Long, val real: Boolean = true, val scroll: String? = null) : Step()
        /** A two finger pinch: one finger along [a], the other along [b] (x, y pairs), over [ms]. */
        class Pinch(val a: FloatArray, val b: FloatArray, val ms: Long) : Step()
        /** A `nav`, shown as the system gesture it stands for ([AgentPointerRules.navPath]). */
        class Nav(val nav: String) : Step()
        /** The viewfinder framing the screen, just before a screenshot. */
        class Shot : Step()
        /** [mark] drawn with the pointer as its pen, over [penMs] (its own pace unless its drawing shares the time out). */
        class Draw(val mark: AgentMark, val penMs: Long = mark.drawMs) : Step() {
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
    /** How far past the target the glide swings, as a share of the way ([AgentPointerRules.overshoot]). */
    private var gOver = 0f
    /** The glide is a lift back over the drag before it: no tail, a little smaller and fainter. */
    private var lifting = false
    /** The line a drag or a system gesture follows, and how long its move takes. */
    private var path: FloatArray? = null
    private var dragMs = 0L
    /** A pinch's second finger: its line, where it is, and when it came down and lifted. */
    private var path2: FloatArray? = null
    private var p2x = 0f
    private var p2y = 0f
    private var p2At = NEVER
    private var p2End = NEVER
    /** The last drag that let go here (x0, y0, x1, y1), so going back over it is a lift; null after anything else. */
    private var lastDrag: FloatArray? = null
    /** When a drag let go, and which way it was moving then (a unit vector), for its small settle. */
    private var settleAt = NEVER
    private var settleDx = 0f
    private var settleDy = 0f

    private enum class Phase { IDLE, GLIDE, PRESS_DOWN, DRAG, HOLD, FRAME, PEN }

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

    // A system gesture's look: which, its line, when it let go (NEVER while it plays) and when it began to hold.
    private var navKind = ""
    private var navLine: FloatArray? = null
    private var navEnd = NEVER
    private var navHeldAt = NEVER

    /** An app opening: the window grows from (x, y) (NaN until a frame places it at the pointer); it may start a little later. */
    private var launchAt = NEVER
    private var launchX = 0f
    private var launchY = 0f
    /** A shortcut's dotted arc, from where the pointer was (NaN until a frame places it) to where the app opens. */
    private var shortcutAt = NEVER
    private var shortX0 = 0f
    private var shortY0 = 0f
    private var shortX1 = 0f
    private var shortY1 = 0f

    private var waitOn = false

    /** Turned into the hand at the person's turn ([yourTurn]), when the morph began, and where it was before, to come back to. */
    private var handOn = false
    private var handAt = NEVER
    private var handFrom: Pair<Float, Float>? = null
    /** Idle: moved to a corner ([park]), and faded out there. */
    private var parked = false
    private var restHidden = false
    /** The glide that comes out of the corner goes quicker. */
    private var fromRest = false
    /** The person touched the screen: the pointer fades back until the agent acts again. */
    private var yielded = false
    /** How much of the pointer shows (0 to 1), following [shownGoal]. */
    private var shown = 1f
    /** Remove animations is on: jumps instead of glides, effects held still. */
    private var calm = false
    /** Glides take this share of their time, as the animator duration scale says (never longer than usual). */
    private var pace = 1f
    private val parkNow = Runnable { park() }
    private val hideNow = Runnable {
        if (parked && idle()) {
            restHidden = true
            postInvalidateOnAnimation()
        }
    }

    private val pointer = Path().apply {
        moveTo(0f, 0f)
        lineTo(3.6f * dp, 15.2f * dp)
        lineTo(7.6f * dp, 8.8f * dp)
        lineTo(15.2f * dp, 4.6f * dp)
        close()
    }
    private val hand = Path().apply {
        // A raised open hand, its middle at (0, 0): the palm, four fingers and the thumb.
        addRoundRect(-6.2f * dp, -2.5f * dp, 6.2f * dp, 8.5f * dp, 4f * dp, 4f * dp, Path.Direction.CW)
        val fingers = floatArrayOf(-4.7f, 7.6f, -1.6f, 9.4f, 1.5f, 9f, 4.5f, 7.2f)
        for (i in 0 until 4) {
            val x = fingers[2 * i] * dp
            addRoundRect(x - 1.45f * dp, -fingers[2 * i + 1] * dp - 1f * dp, x + 1.45f * dp, 0f, 1.45f * dp, 1.45f * dp, Path.Direction.CW)
        }
        val thumb = Path().apply { addRoundRect(-1.5f * dp, -6.5f * dp, 1.5f * dp, 0f, 1.5f * dp, 1.5f * dp, Path.Direction.CW) }
        thumb.transform(Matrix().apply { setRotate(-42f); postTranslate(-5.6f * dp, 4.6f * dp) })
        addPath(thumb)
    }
    private val fx = AgentPointerFx(dp, pointer)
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
        appearAt = AnimationUtils.currentAnimationTimeMillis() - if (calm) APPEAR_MS else 0L
        tailCount = 0
        postInvalidateOnAnimation()
    }

    /** Starts at ([x], [y]) in screen pixels, where it was when it last stepped aside. */
    fun placeAt(x: Float, y: Float) {
        startAt = x to y
        placed = false
    }

    /** Where the pointer is, in screen pixels, or was before it went to wait by the notification; null before it has a place. */
    fun screenPosition(): Pair<Float, Float>? = handFrom ?: if (placed) px to py else startAt

    /**
     * Remove animations is on ([calm]): glides jump and effects hold still.
     * [scale] is the animator duration scale; glides go quicker under 1,
     * never slower, so the agent never waits longer on the pointer.
     */
    fun setMotion(calm: Boolean, scale: Float) {
        this.calm = calm
        fx.calm = calm
        pace = scale.coerceIn(0.1f, 1f)
    }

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
        wake()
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
        fx.clear()
        removeCallbacks(parkNow)
        removeCallbacks(hideNow)
        path2 = null
        lastDrag = null
        settleAt = NEVER
        shortcutAt = NEVER
        lifting = false
        heldDown = false
        presses.clear()
        rings.clear()
        kept.clear()
        framed = false
        shotBackAt = NEVER
        thumb = null
        thumbPaint.shader = null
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
        // With animations off nothing shrinks back in.
        thumb = shot.takeUnless { calm }
        thumbPaint.shader = thumb?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        // A small gulp as it lands.
        dip(now + AgentPointerRules.SHOT_BACK_MS - 90L, 240L)
        postInvalidateOnAnimation()
    }

    /**
     * An app or an app's action opens directly, with nothing tapped: the
     * pointer presses, a dotted arc flies from it to where the app opens,
     * and with [window] a window grows out of the arc's end to fill the
     * screen, as an app opens from its icon. The pointer itself stays.
     */
    fun shortcut(window: Boolean) {
        wake()
        val now = AnimationUtils.currentAnimationTimeMillis()
        if (!calm) {
            shortcutAt = now
            shortX0 = Float.NaN
            presses += longArrayOf(now, 240L)
        }
        if (window && !calm) {
            launchAt = now + AgentPointerRules.SHORTCUT_MS / 2
            launchX = Float.NaN
        }
        postInvalidateOnAnimation()
    }

    /** An action failed: the pointer shakes its head where it is. */
    fun shake() {
        if (calm) return
        shakeAt = AnimationUtils.currentAnimationTimeMillis()
        postInvalidateOnAnimation()
    }

    /** The agent waits ([on]) on the phone or a screen loading: a slow breathing halo, once it has lasted a moment. */
    fun waiting(on: Boolean) {
        if (on == waitOn) return
        waitOn = on
        fx.waiting(on, AnimationUtils.currentAnimationTimeMillis())
        if (on) wake() else rest()
        postInvalidateOnAnimation()
    }

    /** The agent reads the screen: a scan line sweeps down it; the pointer stays where it is. */
    fun scan() {
        fx.scan(AnimationUtils.currentAnimationTimeMillis())
        postInvalidateOnAnimation()
    }

    /** A result was checked and holds: a check pops beside the pointer. */
    fun pop() {
        wake()
        fx.pop(AnimationUtils.currentAnimationTimeMillis())
        postInvalidateOnAnimation()
        rest()
    }

    /** [text] was copied: it rides the pointer as a chip until it is put somewhere. */
    fun carry(text: String) {
        wake()
        fx.carry(text, AnimationUtils.currentAnimationTimeMillis())
        postInvalidateOnAnimation()
        rest()
    }

    /** Another agent, in [color], stopped acting here: its pointer stays a while, dimmed. */
    fun ghost(color: Int) {
        if (!placed || handOn) return
        fx.ghost(color, px, py, AnimationUtils.currentAnimationTimeMillis())
        postInvalidateOnAnimation()
    }

    /** The agent in [color] acts again: no ghost of it. */
    fun unghost(color: Int) {
        fx.unghost(color)
        postInvalidateOnAnimation()
    }

    /**
     * The step is the person's (a code, a password): what was queued goes,
     * and the pointer moves to under the notification that asks them and
     * turns into a waiting hand. [handBack] turns it back.
     */
    fun yourTurn() {
        if (!placed) return
        for (s in queue) s.ready?.complete(false)
        queue.clear()
        val now = AnimationUtils.currentAnimationTimeMillis()
        // Whatever the pointer was pressing or dragging lets go.
        fx.release(now)
        fx.trailEnd(now)
        if (path2 != null && p2End == NEVER) p2End = now
        heldDown = false
        finish(ok = false)
        fx.caretOff()
        wake()
        handFrom = px to py
        handOn = true
        val (x, y) = AgentPointerRules.notificationSpot(ox, oy, ox + width, dp)
        startGlide(x, y, now)
        handAt = now + phaseMs
        postInvalidateOnAnimation()
    }

    /** Back from the person's turn: the hand turns into the pointer again, where it is. */
    fun handBack() {
        if (!handOn) return
        handOn = false
        handFrom = null
        handAt = AnimationUtils.currentAnimationTimeMillis()
        postInvalidateOnAnimation()
    }

    /** The person touches the screen: the pointer fades back, out of their way, until the agent acts again. */
    fun yieldTo() {
        if (yielded) return
        yielded = true
        postInvalidateOnAnimation()
    }

    /** Something to show: out of the corner, back from fading, and no longer yielding. */
    private fun wake() {
        removeCallbacks(parkNow)
        removeCallbacks(hideNow)
        if (parked) {
            parked = false
            fromRest = true
        }
        restHidden = false
        yielded = false
    }

    /** Nothing left to do now: the pointer moves to its corner after [AgentPointerRules.PARK_AFTER_MS], unless something comes first. */
    fun rest() {
        removeCallbacks(parkNow)
        postDelayed(parkNow, AgentPointerRules.PARK_AFTER_MS)
    }

    /** To its corner now, as when it has been idle a while: only for a pointer test ([AgentPointer.demo]). */
    fun restNow() {
        removeCallbacks(parkNow)
        park()
    }

    /** Idle: nothing playing, queued, waited on, carried or framed, and not the person's turn. */
    private fun idle(): Boolean =
        phase == Phase.IDLE && queue.isEmpty() && !waitOn && !handOn && !framed && path2 == null &&
            !fx.carrying(AnimationUtils.currentAnimationTimeMillis())

    /** Out of the way: to a corner, low on the right, and faded after [AgentPointerRules.HIDE_AFTER_MS]. */
    private fun park() {
        if (parked || !placed) return
        if (!idle()) {
            // Still waiting or carrying: look again later.
            rest()
            return
        }
        parked = true
        val (x, y) = AgentPointerRules.parkSpot(ox, oy, ox + width, oy + height, dp)
        startGlide(x, y, AnimationUtils.currentAnimationTimeMillis())
        postInvalidateOnAnimation()
        postDelayed(hideNow, AgentPointerRules.HIDE_AFTER_MS - AgentPointerRules.PARK_AFTER_MS)
    }

    private fun shownGoal(): Float = when {
        restHidden -> 0f
        yielded -> AgentPointerRules.YIELD_ALPHA
        else -> 1f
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
        shown = settle(shown, shownGoal(), 0.16f)
        val l = ox
        val t = oy
        val r = ox + width
        val b = oy + height
        canvas.save()
        canvas.translate(-ox, -oy)
        fx.drawScan(canvas, now, l, t, r, b, accent)
        drawMarks(canvas, now, c)
        drawNav(canvas, now, accent)
        drawShortcut(canvas, now, accent)
        drawLaunch(canvas, now, accent)
        drawShot(canvas, now, accent)
        fx.drawGhosts(canvas, now)
        fx.drawTrail(canvas, now, accent)
        fx.drawEdge(canvas, now, l, t, r, b, accent)
        drawTail(canvas, now, c)
        drawRings(canvas, now, c)
        fx.drawReticle(canvas, now, accent)
        fx.drawHold(canvas, now, accent)
        fx.drawCaret(canvas, now, accent)
        fx.drawWaiting(canvas, now, px + BODY_DX * dp, py + BODY_DY * dp, c, shown)
        drawSecond(canvas, now, c)
        drawPointer(canvas, now, c)
        fx.drawPop(canvas, now, px, py)
        fx.drawChip(canvas, now, px, py, c, shown)
        canvas.restore()
        if (moving(now)) {
            postInvalidateOnAnimation()
        } else {
            // At rest: woken only for a blink, a slow breath or a timeout, not every frame.
            val wake = fx.nextWake(now)
            if (wake > 0L) postInvalidateDelayed(wake)
        }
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
                    // A glide of its own (to the corner, or under the notification) gives way to a step from where it is.
                    if (step == null && queue.isNotEmpty() && !handOn) {
                        lifting = false
                        phase = Phase.IDLE
                        return@repeat
                    }
                    val t = if (phaseMs <= 0L) 1f else (now - phaseStart).toFloat() / phaseMs
                    if (t < 1f) {
                        val e = AgentPointerRules.flight(t, gOver)
                        px = AgentPointerRules.bezier(gx0, gcx, gx1, e)
                        py = AgentPointerRules.bezier(gy0, gcy, gy1, e)
                        return
                    }
                    px = gx1
                    py = gy1
                    lifting = false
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
                    val s = step
                    // A slider's slide is only shown: with the next step waiting it ends at once, so it never holds the agent up.
                    val t = if (s is Step.Drag && !s.real && queue.isNotEmpty()) 1f else (now - phaseStart).toFloat() / phaseMs
                    // A real gesture moves at an even pace, as the phone plays it; a grab and a system gesture ease.
                    val even = (s is Step.Drag && s.real) || s is Step.Pinch
                    if (t < 1f) {
                        // With animations off the pointer is shown where the drag ends, for as long as the real one plays.
                        val f = if (calm) 1f else if (even) t else AgentPointerRules.dragEase(t)
                        along(line, f)
                        path2?.let { second(it, f) }
                        if (s is Step.Drag && s.real) fx.trailAdd(px, py)
                        return
                    }
                    along(line, 1f)
                    path2?.let { second(it, 1f) }
                    if (s is Step.Drag && s.real) fx.trailAdd(px, py)
                    val hold = if (s is Step.Nav) AgentPointerRules.navHoldMs(s.nav) else 0L
                    if (hold > 0L) {
                        ring(px, py, now, hold + 260L, 6f * dp, 30f * dp)
                        navHeldAt = now
                        phase = Phase.HOLD
                        phaseStart = now
                        phaseMs = hold
                    } else {
                        letGo(now)
                    }
                }
                Phase.HOLD -> {
                    // Typing's key pulses are only shown: the next step doesn't wait for them.
                    if (now - phaseStart < phaseMs && !(step is Step.Type && queue.isNotEmpty())) return
                    fx.release(now)
                    if (step is Step.Type) fx.caretDone(now)
                    if (step is Step.Nav) letGo(now) else finish()
                    heldDown = false
                }
                Phase.FRAME -> {
                    if (now - phaseStart < phaseMs) return
                    framed = true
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

    /** A step starts: most glide to where they act; the viewfinder starts from where the pointer is. */
    private fun begin(s: Step, now: Long) {
        // Typing's caret stays only until the agent moves on to something else.
        if (s !is Step.Type) fx.caretOff()
        // Going back over the drag before, for the next flick or scroll, is a lift; anything else forgets that drag.
        val back = lastDrag
        if (s !is Step.Drag && s !is Step.Move) lastDrag = null
        fun lift(x: Float, y: Float) = back != null && AgentPointerRules.isReturn(back[0], back[1], back[2], back[3], x, y, dp)
        when (s) {
            is Step.Tap -> {
                startGlide(s.x, s.y, now)
                // The reticle closes on the target over the glide's last moments, to sit on it as the tap lands.
                val box = s.box
                val half = BARE_AIM_DP * dp
                val closeAt = phaseStart + (phaseMs - AgentPointerRules.RETICLE_MS).coerceAtLeast(0L)
                if (box != null) fx.aim(box.left, box.top, box.right, box.bottom, closeAt) else fx.aim(s.x - half, s.y - half, s.x + half, s.y + half, closeAt)
            }
            is Step.Type -> {
                val box = s.box
                when {
                    s.x.isNaN() -> startGlide(px, py, now)
                    box != null -> {
                        val (x, y) = AgentPointerRules.typingSpot(box.left, box.top, box.right, box.bottom, dp)
                        startGlide(x, y, now)
                    }
                    else -> startGlide(s.x, s.y, now)
                }
            }
            is Step.Move -> startGlide(s.x, s.y, now, lift = lift(s.x, s.y))
            is Step.Drag -> {
                path = s.path
                startGlide(s.path[0], s.path[1], now, lift = lift(s.path[0], s.path[1]))
            }
            is Step.Pinch -> {
                path = s.a
                startGlide(s.a[0], s.a[1], now)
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
                // With animations off the viewfinder is just there; sped up, it is quicker.
                phaseMs = if (calm) 0L else (AgentPointerRules.SHOT_FRAME_MS * pace).toLong()
            }
        }
    }

    /**
     * Flies to (x, y) along one soft arc, quick in flight and slowing near
     * the target, swinging a little past it on a long way and settling. A
     * [lift] (back over the drag before) goes quicker, with no tail and no
     * swing. With Remove animations on, it jumps.
     */
    private fun startGlide(x: Float, y: Float, now: Long, lift: Boolean = false) {
        gx0 = px
        gy0 = py
        gx1 = x
        gy1 = y
        val (cx, cy) = AgentPointerRules.arc(px, py, x, y, dp)
        gcx = cx
        gcy = cy
        phase = Phase.GLIDE
        phaseStart = now
        val distance = hypot(x - px, y - py)
        val ms = if (drawingOn()) AgentPointerRules.drawGlideMs(distance, dp) else AgentPointerRules.glideMs(distance, dp, hurry = hurry() || fromRest)
        fromRest = false
        lifting = lift && !calm
        if (lifting) tailCount = 0
        gOver = if (calm || lift) 0f else AgentPointerRules.overshoot(distance, dp)
        phaseMs = when {
            calm -> 0L
            lift -> (ms * AgentPointerRules.LIFT_SHARE * pace).toLong()
            else -> (ms * pace).toLong()
        }
    }

    /** Steps that could give way wait behind this one: it goes quicker. */
    private fun hurry(): Boolean = queue.any { it.droppable }

    /** A mark of a drawing with more marks still to draw: the pointer goes on to it quickly. */
    private fun drawingOn(): Boolean = step is Step.Draw && queue.any { it is Step.Draw }

    /** A ring at (x, y), unless animations are off. */
    private fun ring(x: Float, y: Float, start: Long, life: Long, from: Float, to: Float) {
        if (!calm) rings += Ring(x, y, start, life, from, to)
    }

    /** A dip of the pointer's size, unless animations are off. */
    private fun dip(start: Long, ms: Long) {
        if (!calm) presses += longArrayOf(start, ms)
    }

    /** At the step's place: its touch begins, and the caller acts with it. */
    private fun arrived(now: Long) {
        val hurry = hurry()
        phaseStart = now
        when (val s = step) {
            is Step.Tap -> {
                signal()
                fx.touched(now)
                if (s.paste) fx.drop(px, py, px, py, now)
                if (s.long) {
                    heldDown = true
                    phase = Phase.HOLD
                    phaseMs = if (hurry) 260L else s.holdMs
                    fx.hold(px, py, now, phaseMs)
                } else {
                    dip(now, 240L)
                    ring(px, py, now, AgentPointerRules.TAP_MS, 4f * dp, 24f * dp)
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
                    dip(at, if (key) 190L else 150L)
                    ring(px, py, at, 340L, 3f * dp, if (key) 20f * dp else 14f * dp)
                }
                val box = s.box
                if (box != null) {
                    // The caret sits just before the pointer's tip, as tall as a line of the field's text.
                    val height = (box.height() * 0.55f).coerceIn(14f * dp, 24f * dp)
                    fx.caret(px - 4f * dp, py, height, now)
                }
                if (fx.carries(s.text)) fx.drop(px, py, px - 4f * dp, py, now)
                phase = Phase.HOLD
                phaseMs = pulses * AgentPointerRules.KEY_PULSE_GAP_MS
            }
            is Step.Drag -> {
                signal()
                heldDown = true
                ring(px, py, now, 300L, 4f * dp, 16f * dp)
                if (s.holdMs >= LinkControl.HOLD_MS) fx.hold(px, py, now, s.holdMs)
                if (s.real) fx.trailStart(px, py)
                s.scroll?.let { fx.edge(it, now) }
                phase = Phase.PRESS_DOWN
                phaseMs = s.holdMs
                dragMs = s.moveMs.coerceIn(DRAG_MIN_MS, DRAG_MAX_MS)
            }
            is Step.Pinch -> {
                signal()
                heldDown = true
                path2 = s.b
                p2x = s.b[0]
                p2y = s.b[1]
                p2At = now
                p2End = NEVER
                ring(px, py, now, 300L, 4f * dp, 16f * dp)
                ring(p2x, p2y, now, 300L, 4f * dp, 16f * dp)
                phase = Phase.PRESS_DOWN
                phaseMs = 0L
                dragMs = s.ms.coerceIn(DRAG_MIN_MS, DRAG_MAX_MS)
            }
            is Step.Nav -> {
                // The shade follows the finger down from the start; back, home and recents go as it lets go.
                if (AgentPointerRules.navFiresAtStart(s.nav)) signal()
                heldDown = true
                ring(px, py, now, 300L, 4f * dp, 16f * dp)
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
                if (s.mark.ink is AgentMark.Ink.Disc) dip(now, 240L)
                penProgress = 0f
                phase = Phase.PEN
                phaseMs = s.penMs.coerceIn(0L, AgentPointerRules.PEN_MAX_MS)
            }
            is Step.Move, is Step.Shot, null -> finish()
        }
    }

    /** The caller acts now. */
    private fun signal() {
        step?.ready?.complete(true)
    }

    /** The finger lifts at the end of a drag, a pinch or a system gesture. */
    private fun letGo(now: Long) {
        heldDown = false
        dip(now, 160L)
        fx.release(now)
        when (val s = step) {
            is Step.Nav -> navEnd = now
            is Step.Drag -> {
                fx.trailEnd(now)
                val line = s.path
                val n = line.size / 2
                lastDrag = floatArrayOf(line[0], line[1], line[2 * n - 2], line[2 * n - 1])
                // A small swing on past the end, the way it was moving, and back.
                val dx = line[2 * n - 2] - line[2 * n - 4]
                val dy = line[2 * n - 1] - line[2 * n - 3]
                val len = hypot(dx, dy)
                if (len > 0.5f && !calm) {
                    settleDx = dx / len
                    settleDy = dy / len
                    settleAt = now
                }
            }
            is Step.Pinch -> {
                fx.trailEnd(now)
                p2End = now
            }
            else -> Unit
        }
        finish()
    }

    /** The step is over; anyone still waiting on it goes ahead ([ok] false: it was cut off). With nothing left, the pointer rests soon. */
    private fun finish(ok: Boolean = true) {
        val was = step
        step?.ready?.complete(ok)
        step = null
        phase = Phase.IDLE
        if (was != null && queue.isEmpty()) rest()
    }

    /** The pinch's second finger at [f] of the way along [line]. */
    private fun second(line: FloatArray, f: Float) {
        val x = px
        val y = py
        along(line, f)
        p2x = px
        p2y = py
        px = x
        py = y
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
        // A lift leaves no tail, so going back for the next flick draws nothing; nor is there one with animations off.
        if (lifting || calm) {
            tailCount = 0
            return
        }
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
            abs(shown - shownGoal()) > 0.002f ||
            kept.any { it.fadeAt != NEVER } ||
            (shakeAt != NEVER && now - shakeAt < AgentPointerRules.SHAKE_MS) ||
            (settleAt != NEVER && now - settleAt < AgentPointerRules.SETTLE_MS) ||
            (handAt != NEVER && now - handAt < AgentPointerRules.HAND_MORPH_MS) ||
            navLine != null || launchAt != NEVER || shortcutAt != NEVER || shotBackAt != NEVER || path2 != null ||
            fx.busy(now)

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

    /**
     * A shortcut's dotted arc: its dots appear from the pointer to where the
     * app opens, bowing up, and fade from the pointer's end as the head
     * lands with a small ring.
     */
    private fun drawShortcut(canvas: Canvas, now: Long, accent: Int) {
        if (shortcutAt == NEVER) return
        val e = now - shortcutAt
        val life = AgentPointerRules.SHORTCUT_MS + SHORTCUT_FADE_MS
        if (e >= life) {
            shortcutAt = NEVER
            return
        }
        if (shortX0.isNaN()) {
            shortX0 = px
            shortY0 = py
            val (x, y) = AgentPointerRules.shortcutEnd(ox, oy, ox + width, oy + height)
            shortX1 = x
            shortY1 = y
            if (launchAt != NEVER && launchX.isNaN()) {
                launchX = x
                launchY = y
            }
        }
        val length = hypot(shortX1 - shortX0, shortY1 - shortY0)
        if (length < 8f * dp) return
        // The arc bows up, the other way from a glide's, so it never reads as the pointer's path.
        val mx = (shortX0 + shortX1) / 2f
        val my = (shortY0 + shortY1) / 2f - length * 0.28f
        val head = AgentPointerRules.ease((e.toFloat() / (AgentPointerRules.SHORTCUT_MS * 0.6f)).coerceIn(0f, 1f))
        val tail = ((e - AgentPointerRules.SHORTCUT_MS * 0.5f) / (life - AgentPointerRules.SHORTCUT_MS * 0.5f)).coerceIn(0f, 1f)
        val dots = (length / (SHORTCUT_GAP_DP * dp)).toInt().coerceIn(4, 60)
        for (i in 0..dots) {
            val u = i.toFloat() / dots
            if (u > head || u < tail) continue
            // Fresh dots by the head are brightest.
            val a = 0.35f + 0.65f * (1f - (head - u).coerceIn(0f, 1f))
            deco.color = faded(accent, a)
            canvas.drawCircle(AgentPointerRules.bezier(shortX0, mx, shortX1, u), AgentPointerRules.bezier(shortY0, my, shortY1, u), 2.2f * dp, deco)
        }
        if (head >= 1f) {
            val q = ((e - AgentPointerRules.SHORTCUT_MS * 0.6f) / 260f).coerceIn(0f, 1f)
            decoLine.color = faded(accent, (1f - q) * 0.9f)
            decoLine.strokeWidth = 2f * dp
            canvas.drawCircle(shortX1, shortY1, (5f + 16f * q) * dp, decoLine)
        }
    }

    /** A rounded window grows from the pointer, or a shortcut's end, to fill the screen, fading as it goes. */
    private fun drawLaunch(canvas: Canvas, now: Long, accent: Int) {
        if (launchAt == NEVER) return
        val e = now - launchAt
        if (e < 0L) return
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
            val t = if (phaseMs <= 0L) 1f else ((now - phaseStart).toFloat() / phaseMs).coerceIn(0f, 1f)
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
        // Lifted off the glass between drags: a little smaller and fainter.
        if (lifting) scale *= LIFT_SCALE
        // A slight lean into the motion, as a hand tilts the pointer; held as a pen, it stands a little more upright.
        val target = if (tailCount >= 2) ((tailX[tailCount - 1] - tailX[0]) / dp * 0.045f).coerceIn(-9f, 9f) else 0f
        lean += (target - lean) * 0.22f
        if (abs(lean) < 0.05f) lean = 0f
        val alpha = shown * if (lifting) LIFT_ALPHA else 1f
        if (alpha <= 0.004f) return
        val light = AgentPointerRules.isLight(c)
        edge.color = faded(if (light) EDGE_ON_LIGHT else Color.WHITE, alpha)
        fill.color = faded(c, alpha)
        shadow.color = Color.argb((60 * alpha).toInt(), 0, 0, 0)
        // A shake moves and tilts only the drawing, as a head shakes no; a drag's settle swings it on and back.
        val shaking = shakeAt != NEVER && now - shakeAt < AgentPointerRules.SHAKE_MS
        val swing = if (settleAt != NEVER) AgentPointerRules.settleOffset(now - settleAt) * dp else 0f
        if (settleAt != NEVER && now - settleAt >= AgentPointerRules.SETTLE_MS) settleAt = NEVER
        val x = px + (if (shaking) AgentPointerRules.shakeOffset(now - shakeAt) * dp else 0f) + settleDx * swing
        val y = py + settleDy * swing
        val tilt = if (shaking) AgentPointerRules.shakeTilt(now - shakeAt) else 0f
        // At the person's turn it turns into a hand; [morph] is how far.
        val m = handMorph(now)
        if (m < 1f) {
            canvas.save()
            canvas.translate(x, y)
            canvas.rotate(lean * (1f - pen) + PEN_TILT * pen + tilt)
            canvas.scale(scale * (1f - m), scale * (1f - m))
            canvas.save()
            canvas.translate(0.6f * dp, 1.2f * dp)
            canvas.drawPath(pointer, shadow)
            canvas.restore()
            canvas.drawPath(pointer, edge)
            canvas.drawPath(pointer, fill)
            canvas.restore()
        }
        if (m > 0f) {
            canvas.save()
            canvas.translate(x, y)
            canvas.scale(m, m)
            canvas.save()
            canvas.translate(0.6f * dp, 1.2f * dp)
            canvas.drawPath(hand, shadow)
            canvas.restore()
            canvas.drawPath(hand, edge)
            canvas.drawPath(hand, fill)
            canvas.restore()
        }
        if (pen > 0.01f) {
            // The pen's tip, in the mark's ink.
            val ink = (step as? Step.Draw)?.mark?.color ?: c
            deco.color = edge.color
            canvas.drawCircle(x, y, 3.6f * dp * pen, deco)
            deco.color = faded(ink, alpha)
            canvas.drawCircle(x, y, 2.4f * dp * pen, deco)
        }
    }

    /** How far the pointer has turned into the waiting hand (0 to 1). */
    private fun handMorph(now: Long): Float {
        if (handAt == NEVER) return 0f
        if (calm) return if (handOn) 1f else 0f
        val q = AgentPointerRules.ease(((now - handAt).toFloat() / AgentPointerRules.HAND_MORPH_MS).coerceIn(0f, 1f))
        return if (handOn) q else 1f - q
    }

    /** A pinch's second finger: a second pointer that comes down with the first, follows its own line, and fades as they lift. */
    private fun drawSecond(canvas: Canvas, now: Long, c: Int) {
        if (path2 == null) return
        val out = if (p2End == NEVER) 1f else 1f - (now - p2End).toFloat() / SECOND_OUT_MS
        if (out <= 0f) {
            path2 = null
            return
        }
        val grow = if (calm) 1f else 0.55f + 0.45f * AgentPointerRules.ease(((now - p2At).toFloat() / APPEAR_MS).coerceIn(0f, 1f))
        val s = grow * heldScale
        val light = AgentPointerRules.isLight(c)
        edge.color = faded(if (light) EDGE_ON_LIGHT else Color.WHITE, out)
        fill.color = faded(c, out)
        shadow.color = Color.argb((60 * out).toInt(), 0, 0, 0)
        canvas.save()
        canvas.translate(p2x, p2y)
        canvas.scale(s, s)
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
        const val NAV_FADE_MS = 200L
        const val LAUNCH_MS = 440L
        const val FLASH_MS = 180L
        /** A shortcut's dots fade from the pointer's end over this long, after the arc lands. */
        const val SHORTCUT_FADE_MS = 260L
        /** A shortcut's dots are this far apart, in dp. */
        const val SHORTCUT_GAP_DP = 9f
        /** The reticle around a bare point (no element), this far each way from it, in dp. */
        const val BARE_AIM_DP = 14f
        /** Lifted between drags: this much of its size, this much of its colour. */
        const val LIFT_SCALE = 0.9f
        const val LIFT_ALPHA = 0.7f
        /** A pinch's second pointer fades this long after the fingers lift. */
        const val SECOND_OUT_MS = 200L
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

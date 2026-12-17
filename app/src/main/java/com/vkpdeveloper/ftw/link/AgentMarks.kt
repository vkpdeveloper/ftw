package com.vkpdeveloper.ftw.link

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One thing an agent draws on the screen for the person to see
 * (`agent.draw`): a circle, box, highlight, underline, strike-through,
 * spotlight, arrow, line, freehand path, numbered badge, tick, cross or
 * words. The pointer draws it: it glides to [pen]'s start, then follows
 * [pen] over [drawMs] while the mark appears under it ([draw] with a growing
 * progress), and the mark stays. A pen of one point is pressed on, as a
 * stamp. Everything is in screen pixels.
 *
 * [AgentMarks.parse] works out the whole shape up front; [draw] only paints
 * it, with paints and a path made on its first frame and reused after,
 * since it runs on every frame while the pointer moves.
 */
internal class AgentMark(
    /** A mark drawn later with the same id replaces this one. */
    val id: String?,
    /** Its own colour, or null to use the agent's. */
    val color: Int?,
    /** Where the pen goes while drawing, x,y pairs in screen pixels, in drawing order (at least one point). */
    val pen: FloatArray,
    /** How long drawing it takes. */
    val drawMs: Long,
    /** What the pen leaves behind. */
    val ink: Ink,
) {
    sealed class Ink {
        /**
         * A line [width] px wide along the pen itself (circle, box, arrow,
         * line, path), on a rim [rim] px wider each side: dark under light
         * colours, white under the rest, so it shows on any background.
         */
        class Stroke(val width: Float, val rim: Float) : Ink()

        /** A see-through marker band [height] px tall along the pen, as a highlighter swipe. */
        class Band(val height: Float) : Ink()

        /**
         * Words [size] px tall in a [halo] px outline of the opposite
         * lightness. Line k's pen runs along its baseline, points 2k to 2k + 1,
         * and the line shows as far as the pen has gone along it.
         */
        class Words(val lines: List<Line>, val size: Float, val halo: Float) : Ink()

        /**
         * The whole screen dimmed but a hole ([hole], corners [radius] px) that
         * shows one thing; the pen draws the hole's edge, [width] px wide, as
         * the dimming comes in. [cover] reaches past the screen's edges.
         */
        class Spot(val hole: AgentMarks.Box, val radius: Float, val width: Float, val cover: AgentMarks.Box) : Ink()

        /**
         * A round stamp of [radius] px at ([cx], [cy]), edged [ring] px in the
         * opposite lightness, that pops in as it is put down: with [label] in
         * it ([size] px), a numbered badge, or else the pen's strokes [width] px
         * wide in it, a tick or a cross.
         */
        class Disc(
            val cx: Float,
            val cy: Float,
            val radius: Float,
            val ring: Float,
            val label: String?,
            val size: Float,
            val width: Float,
        ) : Ink()
    }

    /** Dims the screen: drawn under every other mark. */
    val dims: Boolean get() = ink is Ink.Spot

    /** Drawn in place of [other]: it has the same id, or both are spotlights, since one dims the screen at a time. */
    fun replaces(other: AgentMark): Boolean = (id != null && id == other.id) || (dims && other.dims)

    /** One line of [Ink.Words]: where it starts, its baseline and how wide it is, in screen pixels. */
    class Line(val text: String, val left: Float, val baseline: Float, val width: Float)

    /** How far along the pen each of its points is. */
    private val along = FloatArray(pen.size / 2).also { a ->
        for (k in 1 until a.size) a[k] = a[k - 1] + hypot(pen[2 * k] - pen[2 * k - 2], pen[2 * k + 1] - pen[2 * k - 1])
    }
    private val total = along.last()

    private val inkPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            when (ink) {
                is Ink.Stroke -> line(ink.width, Paint.Cap.ROUND)
                is Ink.Band -> line(ink.height, Paint.Cap.BUTT)
                is Ink.Words -> AgentMarks.letters(this, ink.size)
                is Ink.Spot -> line(ink.width, Paint.Cap.ROUND)
                is Ink.Disc -> style = Paint.Style.FILL
            }
        }
    }
    private val rimPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            when (ink) {
                is Ink.Stroke -> line(ink.width + 2f * ink.rim, Paint.Cap.ROUND)
                is Ink.Words -> {
                    AgentMarks.letters(this, ink.size)
                    line(2f * ink.halo, Paint.Cap.ROUND)
                }
                is Ink.Spot -> style = Paint.Style.FILL
                is Ink.Disc -> line(ink.ring, Paint.Cap.ROUND)
                is Ink.Band -> Unit
            }
        }
    }
    /** A stamp's label or strokes. */
    private val markPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            if (ink is Ink.Disc) {
                if (ink.label != null) {
                    AgentMarks.letters(this, ink.size)
                    textAlign = Paint.Align.CENTER
                } else {
                    line(ink.width, Paint.Cap.ROUND)
                }
            }
        }
    }
    private val path by lazy(LazyThreadSafetyMode.NONE) { Path() }
    /** The dimmed screen with its hole, for a spotlight. */
    private val dimmed by lazy(LazyThreadSafetyMode.NONE) {
        Path().apply {
            if (ink is Ink.Spot) {
                fillType = Path.FillType.EVEN_ODD
                addRect(ink.cover.l, ink.cover.t, ink.cover.r, ink.cover.b, Path.Direction.CW)
                addRoundRect(ink.hole.l, ink.hole.t, ink.hole.r, ink.hole.b, ink.radius, ink.radius, Path.Direction.CW)
            }
        }
    }
    /** The pen length [path] was traced to. */
    private var traced = -1f

    /**
     * Draws the mark [progress] (0 to 1) of the way drawn, so that the part
     * drawn ends where [pen] is at that progress by length. [agentColor] is
     * used unless it has its own [color]; [alpha] (0 to 1) fades it out.
     * The canvas is in screen pixels.
     */
    fun draw(canvas: Canvas, progress: Float, agentColor: Int, alpha: Float) {
        val fade = alpha.coerceIn(0f, 1f)
        if (fade <= 0f || progress <= 0f) return
        val reach = total * progress.coerceAtMost(1f)
        val c = color ?: agentColor
        when (ink) {
            is Ink.Stroke -> {
                trace(reach)
                rimPaint.color = AgentMarks.faded(AgentMarks.rim(c), fade * RIM_ALPHA)
                canvas.drawPath(path, rimPaint)
                inkPaint.color = AgentMarks.faded(c, fade)
                canvas.drawPath(path, inkPaint)
            }
            is Ink.Band -> {
                trace(reach)
                inkPaint.color = AgentMarks.faded(c, fade * BAND_ALPHA)
                canvas.drawPath(path, inkPaint)
            }
            is Ink.Words -> words(canvas, ink, reach, c, fade)
            is Ink.Spot -> {
                // The dimming comes in over the first half, as the pen starts round the hole.
                rimPaint.color = AgentMarks.faded(Color.BLACK, fade * SPOT_ALPHA * min(1f, 2f * progress))
                canvas.drawPath(dimmed, rimPaint)
                trace(reach)
                inkPaint.color = AgentMarks.faded(c, fade)
                canvas.drawPath(path, inkPaint)
            }
            is Ink.Disc -> disc(canvas, ink, progress, reach, c, fade)
        }
    }

    /** The stamp popping in, then its label or the pen's strokes on it. */
    private fun disc(canvas: Canvas, disc: Ink.Disc, progress: Float, reach: Float, c: Int, fade: Float) {
        val on = AgentMarks.rim(c)
        val r = disc.radius * AgentMarks.pop(progress)
        if (r > 0f) {
            inkPaint.color = AgentMarks.faded(c, fade)
            canvas.drawCircle(disc.cx, disc.cy, r, inkPaint)
            rimPaint.color = AgentMarks.faded(on, fade)
            canvas.drawCircle(disc.cx, disc.cy, r, rimPaint)
        }
        if (disc.label != null) {
            markPaint.color = AgentMarks.faded(on, fade * min(1f, 2f * progress))
            val m = markPaint.fontMetrics
            canvas.drawText(disc.label, disc.cx, disc.cy - (m.ascent + m.descent) / 2f, markPaint)
            return
        }
        trace(reach)
        markPaint.color = AgentMarks.faded(on, fade)
        canvas.drawPath(path, markPaint)
    }

    /** [path] as the pen's first [reach] px; kept while the reach stays, as once the mark is whole. */
    private fun trace(reach: Float) {
        if (reach == traced) return
        traced = reach
        path.rewind()
        path.moveTo(pen[0], pen[1])
        // A single point still leaves a dot.
        if (along.size == 1) path.lineTo(pen[0], pen[1])
        for (k in 1 until along.size) {
            if (along[k] <= reach) {
                path.lineTo(pen[2 * k], pen[2 * k + 1])
                continue
            }
            val seg = along[k] - along[k - 1]
            val f = if (seg <= 0f) 1f else (reach - along[k - 1]) / seg
            path.lineTo(pen[2 * k - 2] + (pen[2 * k] - pen[2 * k - 2]) * f, pen[2 * k - 1] + (pen[2 * k + 1] - pen[2 * k - 1]) * f)
            return
        }
    }

    /** Each line as far as the pen has written it: whole, or cut off where the pen is. */
    private fun words(canvas: Canvas, words: Ink.Words, reach: Float, c: Int, fade: Float) {
        rimPaint.color = AgentMarks.faded(AgentMarks.rim(c), fade * HALO_ALPHA)
        inkPaint.color = AgentMarks.faded(c, fade)
        for ((k, line) in words.lines.withIndex()) {
            val shown = reach - along[2 * k]
            if (shown <= 0f) return
            if (shown >= line.width) {
                canvas.drawText(line.text, line.left, line.baseline, rimPaint)
                canvas.drawText(line.text, line.left, line.baseline, inkPaint)
                continue
            }
            val pad = words.halo + 2f
            canvas.save()
            canvas.clipRect(line.left - pad, line.baseline - words.size * 1.25f - pad, line.left + shown, line.baseline + words.size * 0.45f + pad)
            canvas.drawText(line.text, line.left, line.baseline, rimPaint)
            canvas.drawText(line.text, line.left, line.baseline, inkPaint)
            canvas.restore()
        }
    }

    private fun Paint.line(width: Float, cap: Paint.Cap) {
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = cap
        strokeJoin = Paint.Join.ROUND
    }

    private companion object {
        const val RIM_ALPHA = 0.85f
        const val HALO_ALPHA = 0.9f
        const val BAND_ALPHA = 0.38f
        /** How dark a spotlight makes the rest of the screen. */
        const val SPOT_ALPHA = 0.55f
    }
}

/**
 * `agent.draw`'s marks, from the request to [AgentMark]s: checked, sized
 * and placed on the screen, and clamped to it. Plain math, so it is tested
 * on the JVM; only measuring words needs Android's [Paint].
 */
internal object AgentMarks {
    /** Most marks in one request. */
    const val MAX = 12
    const val MAX_POINTS = 200
    const val MAX_TEXT = 200
    const val MAX_ID = 40

    /** Stroke width in dp. */
    const val WIDTH_DP = 4f
    const val MIN_WIDTH_DP = 1f
    const val MAX_WIDTH_DP = 24f

    /** Text size in dp. */
    const val SIZE_DP = 32f
    const val MIN_SIZE_DP = 12f
    const val MAX_SIZE_DP = 160f

    /** Drawing a mark takes at least this long; a stroke at most [STROKE_MAX_MS], words at most [MAX_MS]. */
    const val MIN_MS = 300L
    const val STROKE_MAX_MS = 1_600L
    const val MAX_MS = 2_500L

    /** Around an element: a circle this far out, a box this far, the gap before an arrow's tip or words. */
    const val CIRCLE_PAD_DP = 4f
    const val BOX_PAD_DP = 6f
    const val GAP_DP = 6f
    const val TEXT_GAP_DP = 8f
    /** Words keep this far from the screen's edges. */
    const val TEXT_MARGIN_DP = 12f

    /** A badge's or stamp's width in dp: a badge, a stamp on an element or a point, one on its own in the middle. */
    const val BADGE_DP = 28f
    const val STAMP_DP = 40f
    const val BIG_STAMP_DP = 96f
    const val MIN_DISC_DP = 16f
    /** Most characters on a badge. */
    const val MAX_BADGE = 3
    /** A badge is put down this quickly; a tick or cross takes at least this long, so its pop shows. */
    const val BADGE_MS = 380L
    const val STAMP_MS = 600L
    /** A spotlight's hole is this much bigger than the element, with corners this round. */
    const val SPOT_PAD_DP = 6f
    const val SPOT_RADIUS_DP = 12f

    val KINDS = listOf(
        "circle", "box", "highlight", "underline", "strike", "spotlight", "arrow", "line", "path", "badge", "tick", "cross", "text",
    )

    val COLORS = mapOf(
        "red" to 0xFFEF4444.toInt(),
        "orange" to 0xFFF97316.toInt(),
        "yellow" to 0xFFFACC15.toInt(),
        "green" to 0xFF22C55E.toInt(),
        "blue" to 0xFF3B82F6.toInt(),
        "purple" to 0xFFA855F7.toInt(),
        "pink" to 0xFFEC4899.toInt(),
        "white" to 0xFFFFFFFF.toInt(),
        "black" to 0xFF000000.toInt(),
    )

    private const val DARK = 0xFF18181B.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()

    /** Words' outline, from the baseline up and down, and the space between lines, as parts of the size. */
    private const val ASCENT = 0.95f
    private const val DESCENT = 0.25f
    private const val LINE = 1.2f
    /** Words kept on the agent's own lines while that keeps them at least this big (dp); else they wrap. */
    private const val KEEP_DP = 32f

    private val KIND_LIST = KINDS.dropLast(1).joinToString() + " or " + KINDS.last()
    private val COLOR_LIST = COLORS.keys.joinToString() + " or #RRGGBB"

    /** The screen marks go on: [w] x [h] px at [dp] px per dp. */
    class Screen(val w: Float, val h: Float, val dp: Float)

    /** A rectangle in screen pixels. */
    data class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
        val w get() = r - l
        val h get() = b - t
        val cx get() = (l + r) / 2f
        val cy get() = (t + b) / 2f
        fun grow(by: Float) = Box(l - by, t - by, r + by, b + by)
    }

    /**
     * The marks of an `agent.draw` request's `marks`, in screen pixels, for a
     * [screenW] x [screenH] screen at [density] px per dp. A mark that names
     * an element carries its bounds as `l`, `t`, `r`, `b` (put there by the
     * caller from the agent's read). Throws [LinkError.failed] with a reason
     * the agent can act on for a mark it can't draw. [measure] gives words'
     * width in px at a size in px; by default as [AgentMark] draws them.
     */
    fun parse(
        marks: JSONArray,
        screenW: Int,
        screenH: Int,
        density: Float,
        measure: ((String, Float) -> Float)? = null,
    ): List<AgentMark> {
        if (marks.length() > MAX) throw LinkError.failed("At most $MAX marks go in one request")
        val screen = Screen(screenW.toFloat(), screenH.toFloat(), density.coerceAtLeast(0.5f))
        val widthOf = measure ?: paintWidth()
        return (0 until marks.length()).map { k ->
            val o = marks.optJSONObject(k) ?: throw LinkError.failed("Mark ${k + 1} isn't a mark: send an object with a kind")
            mark(o, k + 1, screen, widthOf)
        }
    }

    private fun mark(o: JSONObject, n: Int, s: Screen, measure: (String, Float) -> Float): AgentMark {
        val kind = text(o, "kind")?.lowercase()
        if (kind == null) throw LinkError.failed("Mark $n needs a kind: $KIND_LIST")
        if (kind !in KINDS) throw LinkError.failed("Mark $n has an unknown kind \"${AgentRules.cap(kind, 30)}\": use $KIND_LIST")
        val name = "Mark $n ($kind)"
        fun fail(why: String): Nothing = throw LinkError.failed("$name $why")
        val id = text(o, "id")?.also { if (it.length > MAX_ID) fail("has an id longer than $MAX_ID characters") }
        val color = text(o, "color")?.let { color(it) ?: fail("has an unknown color \"${AgentRules.cap(it, 30)}\": use $COLOR_LIST") }
        val element = element(o)?.also { if (it.w <= 0f || it.h <= 0f) fail("names an element with no size on the screen. Read the screen again.") }
        val width = (num(o, "width") ?: WIDTH_DP).coerceIn(MIN_WIDTH_DP, MAX_WIDTH_DP) * s.dp
        val stroke = AgentMark.Ink.Stroke(width, RIM_DP * s.dp)
        // Strokes keep their whole width on the screen.
        val inset = width / 2f + stroke.rim
        fun onScreen(box: Box) {
            if (offScreen(box, s)) fail("is off the screen, which is ${s.w.toInt()}×${s.h.toInt()}")
        }

        fun stroked(pen: FloatArray) = AgentMark(id, color, pen, strokeMs(length(pen), s.dp), stroke)

        return when (kind) {
            "circle" -> {
                val (cx, cy, rx, ry) = if (element != null) {
                    val (ax, ay) = ellipseAround(element.w / 2f, element.h / 2f)
                    val pad = CIRCLE_PAD_DP * s.dp + width / 2f
                    listOf(element.cx, element.cy, ax + pad, ay + pad)
                } else {
                    val x = num(o, "x")
                    val y = num(o, "y")
                    val r = num(o, "r")
                    if (x == null || y == null || r == null) fail("needs x, y and r, or an element")
                    if (r <= 0f) fail("needs r above 0")
                    listOf(x, y, r, r)
                }
                onScreen(Box(cx - rx, cy - ry, cx + rx, cy + ry))
                stroked(clamp(loop(cx, cy, rx, ry), s, inset))
            }
            "box" -> {
                val box = element?.grow(BOX_PAD_DP * s.dp + width / 2f) ?: rect(o) ?: fail("needs x, y, w and h, or an element")
                if (box.w <= 0f || box.h <= 0f) fail("needs w and h above 0")
                onScreen(box)
                val fit = within(box, s, inset)
                stroked(roundBox(fit, min(BOX_RADIUS_DP * s.dp, min(fit.w, fit.h) / 2f)))
            }
            "underline", "strike" -> {
                val box = element ?: rect(o) ?: fail("needs x, y, w and h, or an element")
                if (box.w <= 0f || box.h <= 0f) fail("needs w and h above 0")
                onScreen(box)
                stroked(clamp(rule(box, kind == "strike", width, s.dp), s, inset))
            }
            "spotlight" -> {
                val box = element?.grow(SPOT_PAD_DP * s.dp) ?: rect(o) ?: fail("needs x, y, w and h, or an element")
                if (box.w <= 0f || box.h <= 0f) fail("needs w and h above 0")
                onScreen(box)
                val ring = SPOT_RING_DP * s.dp
                val hole = within(box, s, 0f)
                val radius = min(SPOT_RADIUS_DP * s.dp, min(hole.w, hole.h) / 2f)
                val edge = within(box, s, ring / 2f)
                val pen = roundBox(edge, min(radius, min(edge.w, edge.h) / 2f))
                AgentMark(id, color, pen, strokeMs(length(pen), s.dp), AgentMark.Ink.Spot(hole, radius, ring, Box(-s.w, -s.h, 2f * s.w, 2f * s.h)))
            }
            "badge" -> {
                val label = text(o, "text") ?: fail("needs text: its number, or up to $MAX_BADGE characters")
                if (label.length > MAX_BADGE) fail("has more than $MAX_BADGE characters: a badge holds a number or a letter or two")
                val x = num(o, "x")
                val y = num(o, "y")
                if (element == null && (x == null || y == null)) fail("needs x and y, or an element")
                val d = discSize(o, BADGE_DP) * s.dp
                val size = d * BADGE_TEXT
                val r = max(d / 2f, measure(label, size) / 2f + size * 0.4f)
                val ring = ringOf(r, s.dp)
                val at = if (element != null) badgeAt(element, r, ring, s) else x!! to y!!
                if (element == null) onScreen(Box(at.first - r, at.second - r, at.first + r, at.second + r))
                val (cx, cy) = discAt(at, r, ring, s)
                val ink = AgentMark.Ink.Disc(cx, cy, r, ring, label, size, 0f)
                AgentMark(id, color, floatArrayOf(cx, cy), BADGE_MS, ink)
            }
            "tick", "cross" -> {
                val x = num(o, "x")
                val y = num(o, "y")
                if (element == null && (x == null) != (y == null)) fail("needs both x and y, an element, or neither to be in the middle")
                val at = element?.let { it.r to it.t } ?: if (x != null && y != null) x to y else null
                val d = discSize(o, if (at == null) BIG_STAMP_DP else STAMP_DP) * s.dp
                val r = d / 2f
                if (element == null && at != null) onScreen(Box(at.first - r, at.second - r, at.first + r, at.second + r))
                val ring = ringOf(r, s.dp)
                val (cx, cy) = discAt(at ?: (s.w / 2f to s.h / 2f), r, ring, s)
                val pen = if (kind == "tick") tick(cx, cy, r) else cross(cx, cy, r)
                val ink = AgentMark.Ink.Disc(cx, cy, r, ring, null, 0f, r * GLYPH_WIDTH)
                val ms = max(STAMP_MS, strokeMs(length(pen), s.dp))
                AgentMark(id, color ?: COLORS.getValue(if (kind == "tick") "green" else "red"), pen, ms, ink)
            }
            "highlight" -> {
                val box = element?.let { Box(it.l - 4f * s.dp, it.t - 2f * s.dp, it.r + 4f * s.dp, it.b + 2f * s.dp) }
                    ?: rect(o) ?: fail("needs x, y, w and h, or an element")
                if (box.w <= 0f || box.h <= 0f) fail("needs w and h above 0")
                onScreen(box)
                val fit = within(box, s, 0f)
                val pen = floatArrayOf(fit.l, fit.cy, fit.r, fit.cy)
                AgentMark(id, color, pen, strokeMs(length(pen), s.dp), AgentMark.Ink.Band(max(fit.h, 4f * s.dp)))
            }
            "arrow" -> {
                val shaft = if (element != null) arrowAt(element, s) else ends(o) ?: fail("needs x1, y1, x2, y2 or an element")
                onScreen(bounds(shaft))
                val (x1, y1, x2, y2) = clamp(shaft, s, inset)
                if (hypot(x2 - x1, y2 - y1) < 1f) fail("needs its two ends apart")
                stroked(clamp(arrow(x1, y1, x2, y2, width, s.dp), s, inset))
            }
            "line" -> {
                val pen = ends(o) ?: fail("needs x1, y1, x2 and y2")
                onScreen(bounds(pen))
                stroked(clamp(pen, s, inset))
            }
            "path" -> {
                val pen = points(o) ?: fail("needs points: 2 to $MAX_POINTS [x, y] pairs")
                onScreen(bounds(pen))
                stroked(clamp(pen, s, inset))
            }
            else -> { // text
                val words = text(o, "text")?.replace("\r\n", "\n") ?: fail("needs text")
                if (words.length > MAX_TEXT) fail("has more than $MAX_TEXT characters of text")
                val size = (num(o, "size") ?: SIZE_DP).coerceIn(MIN_SIZE_DP, MAX_SIZE_DP) * s.dp
                val x = num(o, "x")
                val y = num(o, "y")
                if (element == null && (x == null) != (y == null)) fail("needs both x and y, an element, or neither to be centred")
                val at = if (element == null && x != null && y != null) x to y else null
                val placed = place(fit(words, size, s, measure), s, element, at)
                if (at != null) onScreen(placed.unclamped)
                AgentMark(id, color, placed.pen, textMs(words.count { !it.isWhitespace() }), placed.ink)
            }
        }
    }

    // ---- shapes ----------------------------------------------------------------

    /**
     * An ellipse through the corners of a box [a] x [b] from its middle (half
     * its width and height): round for a square, flatter for a long row, but
     * less flat than the row, so a circled line of words keeps some height.
     */
    fun ellipseAround(a: Float, b: Float): Pair<Float, Float> {
        val wide = max(a, 1f)
        val tall = max(b, 1f)
        if (wide >= tall) {
            val k = (wide / tall).pow(0.8f)
            val rx = sqrt(wide * wide + k * k * tall * tall)
            return rx to rx / k
        }
        val k = (tall / wide).pow(0.8f)
        val ry = sqrt(tall * tall + k * k * wide * wide)
        return ry / k to ry
    }

    /**
     * A quick marker loop around ([cx], [cy]): it starts a little left of the
     * top, goes round clockwise, and runs on past its start, opening out a
     * little as it goes so the end overlaps the start just outside it.
     */
    fun loop(cx: Float, cy: Float, rx: Float, ry: Float): FloatArray {
        val sweep = 2f * PI.toFloat() + LOOP_OVERLAP
        val steps = ceil(LOOP_STEPS * sweep / (2f * PI.toFloat())).toInt()
        val start = -PI.toFloat() / 2f - 0.45f
        val pen = FloatArray((steps + 1) * 2)
        for (k in 0..steps) {
            val t = k.toFloat() / steps
            val a = start + sweep * t
            val grow = 0.97f + 0.07f * t
            pen[2 * k] = cx + rx * grow * cos(a)
            pen[2 * k + 1] = cy + ry * grow * sin(a)
        }
        return pen
    }

    /** A box with corners of [radius], drawn clockwise from just right of its top left corner back to there. */
    fun roundBox(box: Box, radius: Float): FloatArray {
        val r = radius.coerceIn(0f, min(box.w, box.h) / 2f)
        val pen = FloatArray(2 + 4 * (ARC_STEPS + 1) * 2)
        pen[0] = box.l + r
        pen[1] = box.t
        var at = 2
        // Each corner: its circle's centre, and the angle it starts at (a quarter turn each).
        val corners = arrayOf(
            floatArrayOf(box.r - r, box.t + r, -PI.toFloat() / 2f),
            floatArrayOf(box.r - r, box.b - r, 0f),
            floatArrayOf(box.l + r, box.b - r, PI.toFloat() / 2f),
            floatArrayOf(box.l + r, box.t + r, PI.toFloat()),
        )
        for ((ccx, ccy, from) in corners) {
            for (j in 0..ARC_STEPS) {
                val a = from + PI.toFloat() / 2f * j / ARC_STEPS
                pen[at++] = ccx + r * cos(a)
                pen[at++] = ccy + r * sin(a)
            }
        }
        return pen
    }

    /**
     * An arrow's ends (x1, y1, tip x2, y2) pointing at [e]: from its side with
     * the most room, tip just off its edge. With no room around it (it fills
     * the screen), from inside it up to its middle.
     */
    fun arrowAt(e: Box, s: Screen): FloatArray {
        val gap = GAP_DP * s.dp
        // Below, above, right, left: on a tie, the first.
        val rooms = floatArrayOf(s.h - e.b, e.t, s.w - e.r, e.l)
        val side = rooms.indices.maxBy { rooms[it] }
        val room = rooms[side] - gap - ARROW_MARGIN_DP * s.dp
        if (room < ARROW_MIN_DP * s.dp) return floatArrayOf(e.cx, e.cy + ARROW_MIN_DP * s.dp, e.cx, e.cy)
        val len = room.coerceAtMost(ARROW_MAX_DP * s.dp)
        return when (side) {
            0 -> floatArrayOf(e.cx, e.b + gap + len, e.cx, e.b + gap)
            1 -> floatArrayOf(e.cx, e.t - gap - len, e.cx, e.t - gap)
            2 -> floatArrayOf(e.r + gap + len, e.cy, e.r + gap, e.cy)
            else -> floatArrayOf(e.l - gap - len, e.cy, e.l - gap, e.cy)
        }
    }

    /**
     * The pen of an arrow from (x1, y1) to its tip (x2, y2): the shaft, then
     * the head's two short strokes out from the tip, back along the first.
     */
    fun arrow(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, dp: Float): FloatArray {
        val len = hypot(x2 - x1, y2 - y1)
        val bx = (x1 - x2) / len
        val by = (y1 - y2) / len
        val head = min((len * 0.35f).coerceIn(10f * dp, 18f * dp) + width, len * 0.8f)
        val c = cos(HEAD_ANGLE)
        val sn = sin(HEAD_ANGLE)
        return floatArrayOf(
            x1, y1,
            x2, y2,
            x2 + head * (bx * c - by * sn), y2 + head * (bx * sn + by * c),
            x2, y2,
            x2 + head * (bx * c + by * sn), y2 + head * (-bx * sn + by * c),
        )
    }

    /** An underline just under [box], or a strike-through ([through]) across its middle, [width] px wide. */
    fun rule(box: Box, through: Boolean, width: Float, dp: Float): FloatArray {
        val y = if (through) box.cy else box.b + width / 2f + dp
        return floatArrayOf(box.l, y, box.r, y)
    }

    /** A tick in a stamp of radius [r] at ([cx], [cy]): down its short stroke, then up the long one. */
    fun tick(cx: Float, cy: Float, r: Float): FloatArray =
        floatArrayOf(cx - 0.42f * r, cy + 0.02f * r, cx - 0.12f * r, cy + 0.32f * r, cx + 0.44f * r, cy - 0.3f * r)

    /** A cross in a stamp: corner to corner, back to the middle, then the other stroke through it. */
    fun cross(cx: Float, cy: Float, r: Float): FloatArray {
        val k = 0.32f * r
        return floatArrayOf(cx - k, cy - k, cx + k, cy + k, cx, cy, cx + k, cy - k, cx - k, cy + k)
    }

    /**
     * Where a badge of radius [r] and rim [ring] goes by [e]: just left of it,
     * level with its middle, as steps are numbered down a page; just right of
     * it when there's no room on the left; on its top left corner when it
     * fills the width.
     */
    fun badgeAt(e: Box, r: Float, ring: Float, s: Screen): Pair<Float, Float> {
        val gap = GAP_DP * s.dp
        val reach = discReach(r, ring, s.dp)
        if (e.l - gap - r - reach >= 0f) return e.l - gap - r to e.cy
        if (e.r + gap + r + reach <= s.w) return e.r + gap + r to e.cy
        return e.l to e.t
    }

    /** A stamp of radius [r] and rim [ring] centred on [at], moved just enough to stay whole on the screen as it pops in. */
    fun discAt(at: Pair<Float, Float>, r: Float, ring: Float, s: Screen): Pair<Float, Float> {
        val m = discReach(r, ring, s.dp)
        fun keep(v: Float, size: Float) = if (2f * m >= size) size / 2f else v.coerceIn(m, size - m)
        return keep(at.first, s.w) to keep(at.second, s.h)
    }

    /** How far a stamp reaches from its centre at the top of its pop, rim and margin included. */
    private fun discReach(r: Float, ring: Float, dp: Float): Float = r * POP_PEAK + ring / 2f + DISC_MARGIN_DP * dp

    /**
     * A stamp's size as it is put down, [progress] (0 to 1) of the way drawn:
     * it grows in over the first part, a little past full size, and settles.
     */
    fun pop(progress: Float): Float {
        val t = (progress / POP_PART).coerceIn(0f, 1f) - 1f
        return 1f + (POP_BACK + 1f) * t * t * t + POP_BACK * t * t
    }

    private fun discSize(o: JSONObject, default: Float): Float = (num(o, "size") ?: default).coerceIn(MIN_DISC_DP, MAX_SIZE_DP)

    private fun ringOf(r: Float, dp: Float): Float = max(1.5f * dp, r * 0.08f)

    // ---- words -----------------------------------------------------------------

    /** Words at a [size] in px, measured, in lines. */
    class Fitted(val lines: List<String>, val widths: FloatArray, val size: Float) {
        val w get() = widths.max()
        val h get() = blockHeight(lines.size, size)
    }

    /** Words placed: the drawing, its pen, and where the block was asked to go before it was kept on the screen. */
    class Placed(val ink: AgentMark.Ink.Words, val pen: FloatArray, val unclamped: Box)

    fun blockHeight(lines: Int, size: Float): Float = size * (ASCENT + DESCENT) + (lines - 1) * size * LINE

    /**
     * Words at [size] px on the agent's own lines, or made to fit the screen:
     * smaller on the same lines while that keeps them at least [KEEP_DP]
     * (so "5 + 5 = 10" stays one line however big it is asked for), else
     * wrapped between words at the size asked, and smaller only while that
     * still doesn't fit.
     */
    fun fit(text: String, size: Float, s: Screen, measure: (String, Float) -> Float): Fitted {
        val maxW = s.w - 2f * TEXT_MARGIN_DP * s.dp
        val maxH = s.h - 2f * TEXT_MARGIN_DP * s.dp
        fun measured(lines: List<String>, at: Float) = Fitted(lines, FloatArray(lines.size) { measure(lines[it], at) }, at)
        fun shrink(f: Fitted) = min(1f, min(maxW / max(f.w, 1f), maxH / f.h))

        val given = text.split('\n').map { it.trimEnd() }
        val whole = measured(given, size)
        val k = shrink(whole)
        if (k >= 1f) return whole
        if (size * k >= min(size, KEEP_DP * s.dp)) return measured(given, size * k)
        var at = size
        while (true) {
            val wrapped = measured(wrap(given, maxW) { measure(it, at) }, at)
            val more = shrink(wrapped)
            if (more >= 1f) return wrapped
            // At the smallest size a word too long for a line still has to fit.
            if (at * WRAP_STEP < MIN_SIZE_DP * s.dp) return measured(wrapped.lines, at * more)
            at *= WRAP_STEP
        }
    }

    /** Lines wider than [maxW] broken between words. */
    fun wrap(lines: List<String>, maxW: Float, width: (String) -> Float): List<String> = lines.flatMap { line ->
        if (width(line) <= maxW) return@flatMap listOf(line)
        val out = ArrayList<String>()
        var current = ""
        for (word in line.split(' ').filter { it.isNotEmpty() }) {
            val next = if (current.isEmpty()) word else "$current $word"
            if (current.isNotEmpty() && width(next) > maxW) {
                out += current
                current = word
            } else {
                current = next
            }
        }
        out += current
        out
    }

    /**
     * Where the words go: just above [near] (below it when there's no room
     * above), centred on [at], or in the middle of the screen; then kept on
     * the screen. Each line is centred in the block, and its pen runs along
     * its baseline.
     */
    fun place(f: Fitted, s: Screen, near: Box?, at: Pair<Float, Float>?): Placed {
        val margin = TEXT_MARGIN_DP * s.dp
        val bw = f.w
        val bh = f.h
        val cx: Float
        val top: Float
        when {
            near != null -> {
                cx = near.cx
                val gap = TEXT_GAP_DP * s.dp
                val above = near.t - gap - bh
                val below = near.b + gap
                top = when {
                    above >= margin -> above
                    below + bh <= s.h - margin -> below
                    near.t >= s.h - near.b -> above
                    else -> below
                }
            }
            at != null -> {
                cx = at.first
                top = at.second - bh / 2f
            }
            else -> {
                cx = s.w / 2f
                top = (s.h - bh) / 2f
            }
        }
        val asked = Box(cx - bw / 2f, top, cx + bw / 2f, top + bh)
        val left = asked.l.coerceAtMost(s.w - margin - bw).coerceAtLeast(margin)
        val y0 = top.coerceAtMost(s.h - margin - bh).coerceAtLeast(margin)
        val mid = left + bw / 2f
        val pen = FloatArray(f.lines.size * 4)
        val lines = f.lines.mapIndexed { k, text ->
            val w = f.widths[k]
            val baseline = y0 + ASCENT * f.size + k * LINE * f.size
            val x = mid - w / 2f
            pen[4 * k] = x
            pen[4 * k + 1] = baseline
            pen[4 * k + 2] = x + w
            pen[4 * k + 3] = baseline
            AgentMark.Line(text, x, baseline, w)
        }
        return Placed(AgentMark.Ink.Words(lines, f.size, max(2f * s.dp, f.size * 0.08f)), pen, asked)
    }

    /** How the words are drawn and measured: the system's sans serif, bold, [size] px. */
    fun letters(paint: Paint, size: Float) {
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = size
    }

    private fun paintWidth(): (String, Float) -> Float {
        val paint by lazy(LazyThreadSafetyMode.NONE) { Paint(Paint.ANTI_ALIAS_FLAG) }
        return { text, size ->
            letters(paint, size)
            paint.measureText(text)
        }
    }

    // ---- timing and colour -----------------------------------------------------

    /** A stroke's drawing time: a quick, sure hand, a long one only a little slower. */
    fun strokeMs(lengthPx: Float, dp: Float): Long =
        (250f + 0.5f * lengthPx / dp).toLong().coerceIn(MIN_MS, STROKE_MAX_MS)

    /** Words take a little longer the more letters (not spaces) they have. */
    fun textMs(letters: Int): Long = (250L + 55L * letters).coerceIn(MIN_MS, MAX_MS)

    /** A colour by name ([COLORS]) or as #RRGGBB; null for anything else. */
    fun color(value: String): Int? {
        val v = value.trim().lowercase()
        COLORS[v]?.let { return it }
        if (v.length != 7 || v[0] != '#' || !v.drop(1).all { it in '0'..'9' || it in 'a'..'f' }) return null
        return v.drop(1).toInt(16) or 0xFF000000.toInt()
    }

    /** The edge drawn around [color] so it shows on any background: dark around light colours, as the pointer's own edge. */
    fun rim(color: Int): Int = if (AgentPointerRules.isLight(color)) DARK else WHITE

    /** [color] at [alpha] (0 to 1) of full strength. */
    fun faded(color: Int, alpha: Float): Int = (color and 0xFFFFFF) or ((255f * alpha.coerceIn(0f, 1f)).toInt() shl 24)

    // ---- helpers ---------------------------------------------------------------

    fun length(pen: FloatArray): Float {
        var total = 0f
        for (k in 1 until pen.size / 2) total += hypot(pen[2 * k] - pen[2 * k - 2], pen[2 * k + 1] - pen[2 * k - 1])
        return total
    }

    /** Every point of [pen] at least [inset] px inside the screen. */
    fun clamp(pen: FloatArray, s: Screen, inset: Float): FloatArray {
        val ix = min(inset, s.w / 2f)
        val iy = min(inset, s.h / 2f)
        return FloatArray(pen.size) { k -> if (k % 2 == 0) pen[k].coerceIn(ix, s.w - ix) else pen[k].coerceIn(iy, s.h - iy) }
    }

    /** The part of [box] at least [inset] px inside the screen. */
    private fun within(box: Box, s: Screen, inset: Float): Box {
        val ix = min(inset, s.w / 2f)
        val iy = min(inset, s.h / 2f)
        return Box(box.l.coerceIn(ix, s.w - ix), box.t.coerceIn(iy, s.h - iy), box.r.coerceIn(ix, s.w - ix), box.b.coerceIn(iy, s.h - iy))
    }

    private fun offScreen(box: Box, s: Screen) = box.r <= 0f || box.b <= 0f || box.l >= s.w || box.t >= s.h

    private fun bounds(pen: FloatArray): Box {
        var box = Box(pen[0], pen[1], pen[0], pen[1])
        for (k in 1 until pen.size / 2) {
            val x = pen[2 * k]
            val y = pen[2 * k + 1]
            box = Box(min(box.l, x), min(box.t, y), max(box.r, x), max(box.b, y))
        }
        return box
    }

    private fun num(o: JSONObject, key: String): Float? =
        if (o.isNull(key)) null else o.optDouble(key).takeIf { it.isFinite() }?.toFloat()

    /** A string field, trimmed; null when missing, null or blank. Android's optString would give "null" for null. */
    private fun text(o: JSONObject, key: String): String? =
        if (o.isNull(key)) null else o.optString(key).trim().ifEmpty { null }

    /** The element's bounds the caller put in, if the mark names one. */
    private fun element(o: JSONObject): Box? {
        val l = num(o, "l") ?: return null
        val t = num(o, "t") ?: return null
        val r = num(o, "r") ?: return null
        val b = num(o, "b") ?: return null
        return Box(l, t, r, b)
    }

    private fun rect(o: JSONObject): Box? {
        val x = num(o, "x") ?: return null
        val y = num(o, "y") ?: return null
        val w = num(o, "w") ?: return null
        val h = num(o, "h") ?: return null
        return Box(x, y, x + w, y + h)
    }

    private fun ends(o: JSONObject): FloatArray? {
        val x1 = num(o, "x1") ?: return null
        val y1 = num(o, "y1") ?: return null
        val x2 = num(o, "x2") ?: return null
        val y2 = num(o, "y2") ?: return null
        return floatArrayOf(x1, y1, x2, y2)
    }

    private fun points(o: JSONObject): FloatArray? {
        val points = o.optJSONArray("points") ?: return null
        if (points.length() !in 2..MAX_POINTS) return null
        val pen = FloatArray(points.length() * 2)
        for (k in 0 until points.length()) {
            val p = points.optJSONArray(k) ?: return null
            val x = p.optDouble(0)
            val y = p.optDouble(1)
            if (!x.isFinite() || !y.isFinite()) return null
            pen[2 * k] = x.toFloat()
            pen[2 * k + 1] = y.toFloat()
        }
        return pen
    }

    private const val RIM_DP = 1.25f
    private const val BOX_RADIUS_DP = 10f
    private const val ARROW_MIN_DP = 32f
    private const val ARROW_MAX_DP = 96f
    /** An arrow's tail keeps this far from the screen's edge when there's room. */
    private const val ARROW_MARGIN_DP = 16f
    /** The head's strokes, this far off the shaft (radians). */
    private const val HEAD_ANGLE = 0.5f
    /** A marker loop's points over a full turn, and how far it runs on past its start (radians). */
    private const val LOOP_STEPS = 64
    private const val LOOP_OVERLAP = 0.4f
    /** Points along each of a box's rounded corners. */
    private const val ARC_STEPS = 6
    /** Each try at wrapped words that don't fit is this much smaller. */
    private const val WRAP_STEP = 0.85f
    /** A spotlight's edge, in dp. */
    private const val SPOT_RING_DP = 2.5f
    /** A badge's number, as a part of its width; a tick's or cross's strokes, as a part of its radius. */
    private const val BADGE_TEXT = 0.56f
    private const val GLYPH_WIDTH = 0.17f
    /** A stamp keeps this far from the screen's edges. */
    private const val DISC_MARGIN_DP = 2f
    /** A stamp pops in over this part of its drawing, overshooting by this much (an ease-out-back). */
    private const val POP_PART = 0.45f
    private const val POP_BACK = 1.70158f
    /** The most [pop] reaches with [POP_BACK]: about 1.0998. */
    private const val POP_PEAK = 1.1f
}

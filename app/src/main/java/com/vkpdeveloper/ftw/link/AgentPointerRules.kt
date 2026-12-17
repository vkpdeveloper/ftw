package com.vkpdeveloper.ftw.link

import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The numbers behind Show pointer ([AgentPointer]): the agent's colour, how
 * long a glide takes, the curve it follows and its easing, and the shape of
 * a tap. Plain math, so it is tested on the JVM.
 */
internal object AgentPointerRules {
    /** The act a phone lists when its drawings clear by themselves (`agent.draw`'s `clear_ms`). */
    const val DRAW_CLEARS = "drawClears"
    /** How long a drawing stays when the computer doesn't say: long enough to look at it. */
    const val CLEAR_AFTER_MS = 15_000L
    /** The longest a drawing is kept on a timer; longer only by keeping it (0). */
    const val MAX_CLEAR_AFTER_MS = 600_000L

    /**
     * How long `agent.draw`'s marks stay once drawn: `clear_ms`, kept to
     * [MAX_CLEAR_AFTER_MS]; 0 keeps them until cleared or the agent acts again,
     * and only when asked for; [CLEAR_AFTER_MS] without it.
     */
    fun clearAfterMs(m: JSONObject): Long {
        if (!m.has("clear_ms") || m.isNull("clear_ms")) return CLEAR_AFTER_MS
        val ms = m.optLong("clear_ms", CLEAR_AFTER_MS)
        return if (ms <= 0L) 0L else ms.coerceIn(1_000L, MAX_CLEAR_AFTER_MS)
    }

    /** Pink, for an agent CalmOS has no colour for. */
    const val DEFAULT_COLOR = 0xFFFF4FA3.toInt()

    private val COLORS = mapOf(
        "claude" to 0xFFD97757.toInt(),
        "codex" to 0xFF3B82F6.toInt(),
        "antigravity" to 0xFF8B7CF6.toInt(),
        "copilot" to 0xFF2EA043.toInt(),
        "windsurf" to 0xFF14B8A6.toInt(),
        "opencode" to 0xFFF59E0B.toInt(),
        "zed" to 0xFF6366F1.toInt(),
        "cline" to 0xFF06B6D4.toInt(),
        "goose" to 0xFFFACC15.toInt(),
        "amp" to 0xFFEF4444.toInt(),
        "kiro" to 0xFF9046FF.toInt(),
        "pi" to 0xFF84CC16.toInt(),
    )

    /** Grok's own black and white, drawn light: the dark edge keeps it visible on white. */
    const val GROK_COLOR = 0xFFF4F4F5.toInt()

    /**
     * The pointer's colour for an agent's [mark], as [AgentActivityRules.mark]
     * gives it. The "cursor" mark stands for Grok Build in the computer's list.
     */
    fun color(mark: String?): Int {
        if (mark == "cursor") return GROK_COLOR
        mark?.let { COLORS[it] }?.let { return it }
        return DEFAULT_COLOR
    }

    /** Whether the colour is light enough that the pointer's edge is drawn dark, so it shows on white. */
    fun isLight(color: Int): Boolean {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (0.299 * r + 0.587 * g + 0.114 * b) > 186
    }

    /** Shortest and longest glide. */
    const val GLIDE_MIN_MS = 170L
    const val GLIDE_MAX_MS = 520L

    /**
     * How long a glide of [distancePx] takes, the way a hand moves a pointer:
     * short hops quick, long ones only a little slower ([density] is px per dp).
     * [hurry] (more steps waiting) cuts it, so the pointer keeps up with the agent.
     */
    fun glideMs(distancePx: Float, density: Float, hurry: Boolean = false): Long {
        val dp = distancePx / density.coerceAtLeast(0.5f)
        if (dp < 2f) return 0L
        val ms = 170.0 + 120.0 * sqrt(dp / 100.0)
        val capped = ms.coerceIn(GLIDE_MIN_MS.toDouble(), GLIDE_MAX_MS.toDouble())
        return (if (hurry) capped * 0.55 else capped).toLong()
    }

    /** Between the marks of one drawing, a glide takes this share of its usual time ([drawGlideMs]). */
    const val DRAW_GLIDE_SHARE = 0.45

    /** A glide of [distancePx] on to a mark with more of its drawing still to come: quicker than any other, as a hand moves on while sketching. */
    fun drawGlideMs(distancePx: Float, density: Float): Long = (glideMs(distancePx, density) * DRAW_GLIDE_SHARE).toLong()

    /**
     * Where a glide from (x0, y0) to (x1, y1) bends through: a gentle arc, as a
     * wrist moves, bowing a fixed way so the motion reads as one hand.
     * Short hops go straight. Returns the quadratic curve's control point.
     */
    fun arc(x0: Float, y0: Float, x1: Float, y1: Float, density: Float): Pair<Float, Float> {
        val dx = x1 - x0
        val dy = y1 - y0
        val d = hypot(dx, dy)
        val mx = (x0 + x1) / 2f
        val my = (y0 + y1) / 2f
        if (d < 40f * density) return mx to my
        val bend = min(d * 0.14f, 90f * density)
        // The normal that points up the screen (or right, for a move straight up or down).
        var nx = -dy / d
        var ny = dx / d
        if (ny > 0f || (abs(ny) < 1e-3f && nx < 0f)) {
            nx = -nx
            ny = -ny
        }
        return (mx + nx * bend) to (my + ny * bend)
    }

    /** A glide overshoots its target by at most this share of the way, and at most [OVERSHOOT_DP]. */
    const val OVERSHOOT_SHARE = 0.03f
    const val OVERSHOOT_DP = 5f

    /**
     * How far past its target a glide of [distancePx] swings before it
     * settles, as a share of the way: none on short hops, a few dp on long
     * ones ([density] is px per dp).
     */
    fun overshoot(distancePx: Float, density: Float): Float {
        if (distancePx < 40f * density) return 0f
        return min(OVERSHOOT_SHARE, OVERSHOOT_DP * density / distancePx)
    }

    /**
     * The glide's motion, the way a hand moves a pointer: quick in flight,
     * slowing near the target, swinging [over] past it (a share of the way)
     * and settling back on it as it ends. 0 at the start, 1 at the end.
     */
    fun flight(t: Float, over: Float = 0f): Float {
        val q = t.coerceIn(0f, 1f)
        val arrive = if (q < ARRIVE_BY) cubicBezier(0.35f, 0f, 0.05f, 1f, q / ARRIVE_BY) else 1f
        if (over <= 0f) return arrive
        val u = ((q - 0.5f) / 0.5f).coerceIn(0f, 1f)
        return arrive + over * sin(u * PI.toFloat()) * (1f - u) / BUMP_PEAK
    }

    /** The glide is on its target (apart from the overshoot) by this share of its time. */
    private const val ARRIVE_BY = 0.82f
    /** The overshoot bump's highest point, so [over] is how far it swings. */
    private const val BUMP_PEAK = 0.5792301f

    /**
     * Whether a glide from where a drag ended to (x, y) goes back over the
     * drag (x0, y0 → x1, y1), as a finger lifts and goes back for the next
     * flick of a wheel or the next scroll. Such a glide is a lift: no tail
     * and a quick hop, so repeated drags don't draw a zigzag.
     */
    fun isReturn(x0: Float, y0: Float, x1: Float, y1: Float, x: Float, y: Float, density: Float): Boolean {
        val dx = x1 - x0
        val dy = y1 - y0
        val length = hypot(dx, dy)
        if (length < 24f * density) return false
        if (hypot(x - x0, y - y0) <= length * 0.35f + 24f * density) return true
        val gx = x - x1
        val gy = y - y1
        val g = hypot(gx, gy)
        if (g < 24f * density) return false
        return (dx * gx + dy * gy) / (length * g) < -0.6f
    }

    /** A lift back over a drag takes this share of an ordinary glide's time. */
    const val LIFT_SHARE = 0.7f

    /** A point on the quadratic curve p0 → c → p1 at [t]. */
    fun bezier(p0: Float, c: Float, p1: Float, t: Float): Float {
        val u = 1f - t
        return u * u * p0 + 2f * u * t * c + t * t * p1
    }

    /**
     * The glide's easing: a soft start and a long, gentle settle onto the
     * target, as cubic-bezier(0.3, 0, 0.1, 1).
     */
    fun ease(t: Float): Float = cubicBezier(0.3f, 0f, 0.1f, 1f, t.coerceIn(0f, 1f))

    /** A drag follows the gesture's own timing, eased only at its ends. */
    fun dragEase(t: Float): Float = cubicBezier(0.4f, 0f, 0.6f, 1f, t.coerceIn(0f, 1f))

    /** CSS-style cubic-bezier(x1, y1, x2, y2) at [t]: x solved by Newton's method, then y. */
    fun cubicBezier(x1: Float, y1: Float, x2: Float, y2: Float, t: Float): Float {
        if (t <= 0f) return 0f
        if (t >= 1f) return 1f
        fun coord(a: Float, b: Float, s: Float): Float {
            val u = 1f - s
            return 3f * u * u * s * a + 3f * u * s * s * b + s * s * s
        }
        fun slope(a: Float, b: Float, s: Float): Float {
            val u = 1f - s
            return 3f * u * u * a + 6f * u * s * (b - a) + 3f * s * s * (1f - b)
        }
        var s = t
        repeat(8) {
            val err = coord(x1, x2, s) - t
            if (abs(err) < 1e-5f) return coord(y1, y2, s)
            val d = slope(x1, x2, s)
            if (abs(d) < 1e-6f) return@repeat
            s = (s - err / d).coerceIn(0f, 1f)
        }
        // Bisection when Newton stalls.
        var lo = 0f
        var hi = 1f
        repeat(24) {
            val x = coord(x1, x2, s)
            if (abs(x - t) < 1e-5f) return coord(y1, y2, s)
            if (x < t) lo = s else hi = s
            s = (lo + hi) / 2f
        }
        return coord(y1, y2, s)
    }

    private const val HALF_PI = 1.5707964f

    /** How long a tap's press and ring last. */
    const val TAP_MS = 460L
    /** A long press holds the ring this long before it lets go. */
    const val LONG_PRESS_MS = 650L
    /** Typing: this many soft key pulses, this far apart. */
    const val KEY_PULSES = 3
    const val KEY_PULSE_GAP_MS = 110L
    /** How long the comet tail lingers behind the pointer. */
    const val TAIL_MS = 170L
    /** Fading in and out with the agent. */
    const val FADE_MS = 220L

    /**
     * The pointer's size through a press of [ms] at [t] ms in: it dips quickly
     * and springs back with a small overshoot.
     */
    fun pressScale(t: Long, ms: Long = 220L): Float {
        if (t <= 0L || t >= ms) return 1f
        val p = t.toFloat() / ms
        val dip = if (p < 0.3f) {
            sin(p / 0.3f * HALF_PI)
        } else {
            // Back past rest and settle: a damped wave.
            val q = (p - 0.3f) / 0.7f
            (1f - q) * (1f - q) * cos(q * HALF_PI * 3f)
        }
        return 1f - 0.18f * dip
    }

    /** A shake when an action fails lasts this long. */
    const val SHAKE_MS = 420L

    /**
     * How far (dp, sideways) the pointer is shaken [t] ms into a shake: a
     * quick head shake, a few swings that die away over [SHAKE_MS].
     */
    fun shakeOffset(t: Long): Float {
        if (t <= 0L || t >= SHAKE_MS) return 0f
        val p = t.toFloat() / SHAKE_MS
        return SHAKE_DP * (1f - p) * (1f - p) * sin(p * SHAKE_TURNS * 2f * PI.toFloat())
    }

    private const val SHAKE_DP = 6f
    private const val SHAKE_TURNS = 3.5f

    /** Of two presses under way, the one that moves the pointer more, its dip or its rebound. */
    fun strongerPress(a: Float, b: Float): Float = if (abs(b - 1f) > abs(a - 1f)) b else a

    /**
     * The pointer's drawn size from its press ([pressScale]) and how far it
     * is held down (1 free, smaller held): both shrink it, and the press's
     * rebound past full size shows too, so a tap springs back.
     */
    fun drawnScale(press: Float, held: Float): Float = press * held

    /** A ring's radius ([from] to [to]) and strength (1 to 0) at [p] of its life. */
    fun ring(p: Float, from: Float, to: Float): Pair<Float, Float> {
        val q = p.coerceIn(0f, 1f)
        val grow = 1f - (1f - q) * (1f - q) * (1f - q)
        return (from + (to - from) * grow) to (1f - q) * (1f - q)
    }

    // ---- aiming, holding, letting go -------------------------------------------

    /** The reticle closes on a target over the end of the glide, this long; a tap never waits on it. */
    const val RETICLE_MS = 140L
    /** It stays on the target this long after the touch, then fades. */
    const val RETICLE_STAY_MS = 220L
    /** How far outside the target the reticle starts, in dp. */
    const val RETICLE_FROM_DP = 12f

    /** How far outside the target the reticle is (dp) [t] ms after it starts closing in. */
    fun reticleGap(t: Long): Float {
        val p = (t.toFloat() / RETICLE_MS).coerceIn(0f, 1f)
        return RETICLE_FROM_DP * (1f - cubicBezier(0.2f, 0f, 0f, 1f, p))
    }

    /** A drag that lets go swings on a little past its end and settles, this long. */
    const val SETTLE_MS = 300L
    private const val SETTLE_DP = 3.5f

    /** How far (dp) past a drag's end the pointer is [t] ms after it let go: a small swing on and back. */
    fun settleOffset(t: Long): Float {
        if (t <= 0L || t >= SETTLE_MS) return 0f
        val p = t.toFloat() / SETTLE_MS
        return SETTLE_DP * (1f - p) * (1f - p) * sin(p * 2.5f * PI.toFloat())
    }

    /** A swipe's trail stays on the screen this long after the finger lifts, fading. */
    const val TRAIL_FADE_MS = 420L

    /** The edge arrow for a scroll [direction] on the screen (l, t, r, b): x, y and the way it points, in degrees (0 points right, 90 down). */
    fun edgeArrow(direction: String, l: Float, t: Float, r: Float, b: Float, density: Float): FloatArray {
        val mx = (l + r) / 2f
        val my = (t + b) / 2f
        return when (direction) {
            "up" -> floatArrayOf(mx, t + 64f * density, 270f)
            "left" -> floatArrayOf(l + 30f * density, my, 180f)
            "right" -> floatArrayOf(r - 30f * density, my, 0f)
            else -> floatArrayOf(mx, b - 72f * density, 90f)
        }
    }

    /** The edge arrow shows this long. */
    const val EDGE_ARROW_MS = 700L

    // ---- typing -----------------------------------------------------------------

    /** The caret blinks on and off this fast, as a text cursor does. */
    const val CARET_BLINK_MS = 530L
    /** After typing, the caret stays this long unless the agent moves on. */
    const val CARET_STAY_MS = 1_100L

    /** Whether the caret shows [t] ms after typing began: on first, then blinking. */
    fun caretOn(t: Long): Boolean = t < 0L || (t / CARET_BLINK_MS) % 2L == 0L

    /**
     * Where the pointer parks to type in a field (l, t, r, b): just inside
     * its start, where text goes in, centred on its height.
     */
    fun typingSpot(l: Float, t: Float, r: Float, b: Float, density: Float): Pair<Float, Float> {
        val inset = min(20f * density, (r - l) / 4f)
        return (l + inset) to (t + b) / 2f
    }

    // ---- waiting ----------------------------------------------------------------

    /** A wait or a screen load shows only once it has lasted this long, so quick ones don't flicker. */
    const val LOAD_GRACE_MS = 450L
    /** One slow breath of the waiting halo. */
    const val BREATH_MS = 1_600L
    /** The waiting halo is drawn this often, not every frame, to spare the battery. */
    const val WAIT_FRAME_MS = 40L

    /** How far through a breath (0 to 1 and back) the halo is [t] ms in. */
    fun breath(t: Long): Float = 0.5f - 0.5f * cos(2f * PI.toFloat() * (t % BREATH_MS) / BREATH_MS)

    // ---- results ----------------------------------------------------------------

    /** The check that pops beside the pointer when a result is confirmed shows this long. */
    const val POP_MS = 900L

    /** The check's size [t] ms in: it pops in past full size, settles, and holds. */
    fun popScale(t: Long): Float {
        if (t <= 0L) return 0f
        if (t >= 260L) return 1f
        val p = t / 260f
        return if (p < 0.55f) 1.18f * cubicBezier(0.2f, 0f, 0.4f, 1f, p / 0.55f) else 1.18f - 0.18f * cubicBezier(0.4f, 0f, 0.2f, 1f, (p - 0.55f) / 0.45f)
    }

    /** How much the check shows [t] ms in: fully, then fading over its last part. */
    fun popAlpha(t: Long): Float {
        if (t <= 0L || t >= POP_MS) return 0f
        val fade = POP_MS - 260L
        return if (t < fade) 1f else 1f - (t - fade).toFloat() / 260f
    }

    /** A head shake's tilt (degrees) [t] ms into a shake, with its sideways swing. */
    fun shakeTilt(t: Long): Float = shakeOffset(t) * 1.6f

    // ---- shortcuts ----------------------------------------------------------------

    /** The dotted arc of a shortcut (an app or action opened by intent, nothing tapped) runs this long. */
    const val SHORTCUT_MS = 420L

    /** Where a shortcut's arc lands on the screen (l, t, r, b): where the app opens, a little above the middle. */
    fun shortcutEnd(l: Float, t: Float, r: Float, b: Float): Pair<Float, Float> = (l + r) / 2f to t + (b - t) * 0.42f

    // ---- the person's turn ----------------------------------------------------------

    /** The waiting hand stays up by the notification this long, then steps aside. */
    const val HAND_STAY_MS = 2_400L
    /** The pointer turns into the hand over this long. */
    const val HAND_MORPH_MS = 240L

    /** Where the notification for the person's step shows (the top of the screen l, t, r, b): the hand waits under it. */
    fun notificationSpot(l: Float, t: Float, r: Float, density: Float): Pair<Float, Float> = (l + r) / 2f to t + 56f * density

    // ---- out of the way ----------------------------------------------------------------

    /** With nothing to do for this long, the pointer moves to a corner. */
    const val PARK_AFTER_MS = 1_800L
    /** Parked, it fades out after this long. */
    const val HIDE_AFTER_MS = 4_000L
    /** The person touched the screen: the pointer fades to this much and lets them drive. */
    const val YIELD_ALPHA = 0.12f
    /** A touch within this long of the agent's own gesture is the agent's, not the person's. */
    const val OWN_TOUCH_MS = 250L

    /** Where the pointer parks on the screen (l, t, r, b): low on the right, clear of the gesture bar. */
    fun parkSpot(l: Float, t: Float, r: Float, b: Float, density: Float): Pair<Float, Float> =
        (r - min(44f * density, (r - l) / 6f)) to (b - min(150f * density, (b - t) / 5f))

    // ---- carrying text ------------------------------------------------------------------

    /** Copied text rides the pointer this long, unless pasted first. */
    const val CARRY_MS = 9_000L
    /** The chip drops into the field it is pasted in over this long. */
    const val DROP_MS = 300L
    /** The chip shows at most this many characters. */
    const val CHIP_CHARS = 18

    /** What the chip shows of [text]: one line, cut with an ellipsis past [CHIP_CHARS]. */
    fun chipText(text: String): String {
        val line = text.replace(Regex("\\s+"), " ").trim()
        if (line.length <= CHIP_CHARS) return line
        return line.take(CHIP_CHARS - 1).trimEnd() + "…"
    }

    // ---- two agents ---------------------------------------------------------------------

    /** Another agent's pointer stays where it last acted this long, dimmed, before it fades. */
    const val GHOST_MS = 8_000L

    /**
     * [color], or one turned around the colour wheel until it is far from
     * every colour in [taken], so two agents on the phone (two of the same
     * kind too) get pointers you can tell apart.
     */
    fun distinct(color: Int, taken: Collection<Int>): Int {
        var c = color
        repeat(4) {
            if (taken.none { close(it, c) }) return c
            c = turned(c, 137f)
        }
        return c
    }

    private fun close(a: Int, b: Int): Boolean {
        val dr = ((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)
        val dg = ((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)
        val db = (a and 0xFF) - (b and 0xFF)
        return dr * dr + dg * dg + db * db < 70 * 70
    }

    /** [color] with its hue turned by [degrees], keeping its saturation and brightness. */
    fun turned(color: Int, degrees: Float): Int {
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        var h = when {
            d == 0f -> 0f
            max == r -> 60f * (((g - b) / d) % 6f)
            max == g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }
        // A grey has no hue to turn: it gets one.
        val s = if (max == 0f) 0f else d / max
        val sat = if (s < 0.25f) 0.6f else s
        val v = if (s < 0.25f) 0.85f else max
        h = ((h + degrees) % 360f + 360f) % 360f
        val c = v * sat
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        fun ch(f: Float) = ((f + m) * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(r1) shl 16) or (ch(g1) shl 8) or ch(b1)
    }

    // ---- waiting on the pointer -----------------------------------------------

    /** Past its longest glide, a caller waits this much more for the pointer before acting anyway. */
    const val LEAD_SLACK_MS = 200L

    /**
     * How long an action waits for the pointer to get there first, when the
     * pointer's own motion runs [afterGlideMs] past its glide before the
     * action fires. A stalled pointer never holds the agent longer.
     */
    fun leadCapMs(afterGlideMs: Long = 0L): Long = GLIDE_MAX_MS + afterGlideMs.coerceAtLeast(0L) + LEAD_SLACK_MS

    /**
     * Longest an `agent.draw` waits for its marks to be drawn: past the
     * longest request the phone takes (12 marks of words at most 2.5 s each,
     * a glide before each, about 36.5 s), and under the computer's 45 s wait
     * for the reply. Only a stalled pointer reaches it.
     */
    const val DRAW_WAIT_MAX_MS = 40_000L

    /** How long marks taking [drawMs] each may take to draw: a glide to each, then its drawing, capped. */
    fun drawCapMs(drawMs: List<Long>): Long =
        (drawMs.sumOf { GLIDE_MAX_MS + it.coerceIn(0L, PEN_MAX_MS) } + LEAD_SLACK_MS).coerceAtMost(DRAW_WAIT_MAX_MS)

    /** Longest the pen takes over one mark. */
    const val PEN_MAX_MS = 10_000L

    /**
     * The pen's time over all the marks of one drawing together: a drawing
     * whose marks would take longer at their own pace ([AgentMark.drawMs])
     * shares this out among them, in proportion, so many marks come out
     * about as quickly as a few.
     */
    const val DRAW_PEN_BUDGET_MS = 1_200L
    /** In a shared-out drawing the pen still spends this long on a mark (or its own time, if less), so it is seen being drawn. */
    const val PEN_FLOOR_MS = 100L

    /** How long the pen takes over each of marks whose own pace is [drawMs] when they are drawn together ([DRAW_PEN_BUDGET_MS]). */
    fun penMs(drawMs: List<Long>): List<Long> {
        val pens = drawMs.map { it.coerceIn(0L, PEN_MAX_MS) }
        val total = pens.sum()
        if (total <= DRAW_PEN_BUDGET_MS) return pens
        val share = DRAW_PEN_BUDGET_MS.toDouble() / total
        return pens.map { maxOf(minOf(it, PEN_FLOOR_MS), (it * share).toLong()) }
    }

    // ---- the screenshot ------------------------------------------------------

    /** The viewfinder's corners grow out of the pointer to frame the screen this fast; the capture waits on it. */
    const val SHOT_FRAME_MS = 170L
    /** After the capture: a soft flash, and the shot shrinks back into the pointer. */
    const val SHOT_BACK_MS = 560L
    /** The kept copy of a screenshot is this many times smaller than the shot. */
    const val THUMB_SHRINK = 5

    // ---- reading -------------------------------------------------------------

    /** The scan line sweeps down the screen this long while the agent reads it. */
    const val SCAN_MS = 560L

    /**
     * How far down the screen the scan line is (0 at the top, 1 at the
     * bottom) [t] ms in: even through the middle, easing at both ends.
     */
    fun scanAt(t: Long): Float = cubicBezier(0.45f, 0f, 0.55f, 1f, (t.toFloat() / SCAN_MS).coerceIn(0f, 1f))

    /** How bright the scan line is [t] ms in: in quickly, out as it reaches the bottom. */
    fun scanAlpha(t: Long): Float {
        if (t <= 0L || t >= SCAN_MS) return 0f
        val p = t.toFloat() / SCAN_MS
        return min(1f, p * 8f) * min(1f, (1f - p) * 5f)
    }

    // ---- system gestures -----------------------------------------------------

    /** The pointer presses at a system gesture's start this long before it moves. */
    const val NAV_DOWN_MS = 40L

    /** How long a `nav`'s gesture moves. */
    fun navMs(nav: String): Long = when (nav) {
        "back", "home" -> 220L
        "quick_settings" -> 320L
        else -> 260L
    }

    /** Recents holds at the top of its swipe, as a finger does to bring them up. */
    fun navHoldMs(nav: String): Long = if (nav == "recents") 320L else 0L

    /**
     * Whether the action fires as the gesture starts: the shade follows the
     * finger down. Back, home and recents fire as the finger lets go.
     */
    fun navFiresAtStart(nav: String): Boolean = nav == "notifications" || nav == "quick_settings"

    /** From the pointer's arrival at a gesture's start to the moment its action fires. */
    fun navLeadMs(nav: String): Long = if (navFiresAtStart(nav)) 0L else NAV_DOWN_MS + navMs(nav) + navHoldMs(nav)

    /**
     * The system gesture a `nav` stands for on the screen (l, t, r, b), the
     * pointer at (px, py): x0, y0, x1, y1. Back slides in from the edge
     * nearer the pointer, at its height; home swipes up from the bottom
     * middle, recents further; the shade pulls down from the top, quick
     * settings further.
     */
    fun navPath(nav: String, l: Float, t: Float, r: Float, b: Float, px: Float, py: Float, density: Float): FloatArray {
        val w = r - l
        val h = b - t
        val mx = (l + r) / 2f
        return when (nav) {
            "back" -> {
                val y = py.coerceIn(t + h * 0.25f, t + h * 0.8f)
                val pull = min(72f * density, w * 0.2f)
                if (px < mx) floatArrayOf(l + 2f * density, y, l + 2f * density + pull, y) else floatArrayOf(r - 2f * density, y, r - 2f * density - pull, y)
            }
            "home" -> floatArrayOf(mx, b - 8f * density, mx, b - min(150f * density, h * 0.22f))
            "recents" -> floatArrayOf(mx, b - 8f * density, mx, b - min(250f * density, h * 0.36f))
            else -> {
                val x = px.coerceIn(l + w * 0.2f, r - w * 0.2f)
                val reach = if (nav == "quick_settings") h * 0.55f else min(h * 0.34f, 300f * density)
                floatArrayOf(x, t + 6f * density, x, t + reach)
            }
        }
    }
}

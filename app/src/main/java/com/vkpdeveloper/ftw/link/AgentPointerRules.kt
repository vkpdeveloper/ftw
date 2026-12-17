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

    // ---- the screenshot ------------------------------------------------------

    /** The viewfinder's corners grow out of the pointer to frame the screen this fast; the capture waits on it. */
    const val SHOT_FRAME_MS = 170L
    /** After the capture: a soft flash, and the shot shrinks back into the pointer. */
    const val SHOT_BACK_MS = 560L
    /** The kept copy of a screenshot is this many times smaller than the shot. */
    const val THUMB_SHRINK = 5

    // ---- reading -------------------------------------------------------------

    /**
     * The reading sweep's parts, in ms: to the first line, then each line
     * read left to right with a quick return to the start of the next.
     */
    val READ_PARTS = longArrayOf(150L, 130L, 60L, 130L, 60L, 130L)
    const val READ_LINES = 3

    /**
     * The sweep's points from (x, y), where the pointer is, over the screen
     * (l, t, r, b): the first line's start, then each line's start and end,
     * down the screen, the last line shorter as a paragraph ends. Part k of
     * [READ_PARTS] runs from point k to point k + 1.
     */
    fun readPath(x: Float, y: Float, l: Float, t: Float, r: Float, b: Float): FloatArray {
        val w = r - l
        val h = b - t
        val out = FloatArray(2 + READ_LINES * 4)
        out[0] = x
        out[1] = y
        for (i in 0 until READ_LINES) {
            val ly = t + h * (0.27f + 0.2f * i)
            val sx = l + w * 0.16f
            out[2 + 4 * i] = sx
            out[3 + 4 * i] = ly
            out[4 + 4 * i] = sx + w * READ_WIDTHS[i]
            out[5 + 4 * i] = ly
        }
        return out
    }

    private val READ_WIDTHS = floatArrayOf(0.68f, 0.62f, 0.42f)

    /** Which of [parts] is under way [ms] in, and how far through it (0 to 1); past the end, the last one, done. */
    fun partAt(parts: LongArray, ms: Long): Pair<Int, Float> {
        var left = ms.coerceAtLeast(0L)
        for (k in parts.indices) {
            if (left < parts[k]) return k to left.toFloat() / parts[k]
            left -= parts[k]
        }
        return parts.lastIndex to 1f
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

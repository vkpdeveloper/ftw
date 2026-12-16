package com.vkpdeveloper.ftw.link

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
}

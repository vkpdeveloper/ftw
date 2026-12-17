package com.vkpdeveloper.ftw.link

import kotlin.math.abs

/**
 * When the screen counts as settled after an agent's action, from the
 * accessibility events that came after it. Free of Android, so the rules can
 * be tested over event traces (apps/desktop/bench/settle-sim.ts, rule E):
 *
 * - Only the app in front counts: the status bar, the keyboard and other apps
 *   don't. A new window from another app (a share sheet, a permission
 *   dialog, the app a link opened) puts that app in front.
 * - A view that keeps changing at a steady beat for over [TICK_SPAN_MS] is an
 *   animation (a clock, typing dots, a seek bar, a shimmer) and stops counting;
 *   transitions and scrolls end sooner. Views are told apart only by window,
 *   class and kind of change, so up to [BEATS] beats may share one.
 * - Settled [QUIET_MS] after the last change that counts, [WINDOW_QUIET_MS]
 *   after a new window, or [NOTHING_MS] after the action when nothing counted.
 *
 * [AgentScreen.settle] also keeps waiting while a loading spinner shows, and
 * stops at its cap whatever happens. [anyApp] counts every app, for actions
 * that open the system's own screens (notifications, quick settings, recents).
 */
internal class AgentSettle(
    private val since: Long,
    foreground: String?,
    private val ignored: Set<String>,
    private val anyApp: Boolean = false,
) {
    private var front: String? = foreground
    private var last = -1L
    private var lastWindow = false

    private val tickT = LongArray(TICKS)
    private val tickKey = IntArray(TICKS)
    private var ticks = 0
    private val times = LongArray(TICKS)
    private val used = BooleanArray(TICKS)
    private val chain = IntArray(TICKS)

    /** One event: [t] in uptime ms, [kind] one of [STATE], [CONTENT], [SCROLL], [WINDOWS], from [pkg], about the view [key]. */
    fun feed(t: Long, kind: Int, pkg: String?, key: Int) {
        if (t < since) return
        if (kind == STATE && pkg != null && pkg !in ignored) front = pkg
        if (front == null && pkg != null && pkg !in ignored) front = pkg
        val own = anyApp || kind == WINDOWS || (pkg != null && pkg == front)
        if (!own) return
        if (kind == CONTENT) {
            remember(t, key)
            if (ticking(t, key)) return
        }
        last = t
        lastWindow = kind == STATE
    }

    /** When the screen counts as settled, if nothing more comes. */
    fun quietAt(): Long = if (last < 0) since + NOTHING_MS else last + if (lastWindow) WINDOW_QUIET_MS else QUIET_MS

    fun settled(now: Long): Boolean = now >= quietAt()

    private fun remember(t: Long, key: Int) {
        tickT[ticks % TICKS] = t
        tickKey[ticks % TICKS] = key
        ticks++
    }

    /**
     * Whether [key]'s change at [t] is part of an animation: it falls on a steady beat, and at most [BEATS] interleaved beats
     * (two views of one kind in one window, say a clock and typing dots) explain every change of [key] in the last
     * [TICK_WINDOW_MS]. Changes that no beat explains, as when a list loads, are real.
     */
    private fun ticking(t: Long, key: Int): Boolean {
        var n = 0
        for (k in maxOf(0, ticks - TICKS) until ticks) {
            val at = tickT[k % TICKS]
            if (tickKey[k % TICKS] == key && t - at <= TICK_WINDOW_MS) {
                times[n] = at
                used[n] = false
                n++
            }
        }
        if (n < TICK_MIN) return false
        for (b in 0 until BEATS) {
            var top = n - 1
            while (top >= 0 && used[top]) top--
            if (top < 0) return true
            if (!beat(top)) return false
        }
        for (k in 0 until n) if (!used[k]) return false
        return true
    }

    /**
     * Marks the beat that ends at change [top], if there is one: [TICK_MIN] or more changes over [TICK_SPAN_MS] whose gaps
     * differ by at most twice [TICK_JITTER_MS] or a fifth of the shortest, since Android sends changes on frame boundaries.
     * One missed step is allowed, as when Android folds two views' changes into one event from their parent.
     */
    private fun beat(top: Int): Boolean {
        for (j in top - 1 downTo 0) {
            if (used[j]) continue
            val step = times[top] - times[j]
            if (step < 2 * TICK_JITTER_MS) continue
            if (3 * step > TICK_WINDOW_MS) return false
            val tol = maxOf(TICK_JITTER_MS, step / 4)
            var size = 0
            chain[size++] = top
            var at = top
            var missed = false
            var low = Long.MAX_VALUE
            var high = Long.MIN_VALUE
            while (true) {
                var steps = 1
                var next = near(at - 1, times[at] - step, tol)
                if (next < 0 && !missed) {
                    steps = 2
                    next = near(at - 1, times[at] - 2 * step, tol)
                    missed = next >= 0
                }
                if (next < 0) break
                val gap = (times[at] - times[next]) / steps
                low = minOf(low, gap)
                high = maxOf(high, gap)
                chain[size++] = next
                at = next
            }
            if (size >= TICK_MIN && times[top] - times[at] >= TICK_SPAN_MS && high - low <= maxOf(2 * TICK_JITTER_MS, low / 5)) {
                for (k in 0 until size) used[chain[k]] = true
                return true
            }
        }
        return false
    }

    /** The change at or before [from], not yet in a beat, closest to [want] and within [tol] of it; -1 if none. */
    private fun near(from: Int, want: Long, tol: Long): Int {
        var found = -1
        var i = from
        while (i >= 0 && times[i] >= want - tol) {
            if (!used[i] && abs(times[i] - want) <= tol && (found < 0 || abs(times[i] - want) < abs(times[found] - want))) found = i
            i--
        }
        return found
    }

    /**
     * The service's recent events, newest last, for [AgentScreen.settle] to
     * replay. Written on every accessibility event, so it only copies four
     * values into arrays.
     */
    class Events(private val size: Int = 256) {
        private val times = LongArray(size)
        private val kinds = IntArray(size)
        private val keys = IntArray(size)
        private val pkgs = arrayOfNulls<String>(size)
        private val displays = IntArray(size)
        private var count = 0L

        /** One event; [display] is the screen it came from (0, the phone's own, before Android 11). */
        @Synchronized
        fun add(t: Long, kind: Int, pkg: String?, key: Int, display: Int = 0) {
            val at = (count % size).toInt()
            times[at] = t
            kinds[at] = kind
            keys[at] = key
            pkgs[at] = pkg
            displays[at] = display
            count++
        }

        /**
         * Hands every event from number [from] on (the oldest kept, if older) to [each], only those from
         * [display] when one is given, so apps on Dev Mode's other test displays don't keep a screen from
         * settling; returns the number to go on from.
         */
        @Synchronized
        fun drain(from: Long, display: Int? = null, each: (t: Long, kind: Int, pkg: String?, key: Int) -> Unit): Long {
            for (seq in maxOf(from, count - size, 0L) until count) {
                val at = (seq % size).toInt()
                // An event with no display (-1) could be from any, so it counts.
                if (display != null && displays[at] != display && displays[at] != -1) continue
                each(times[at], kinds[at], pkgs[at], keys[at])
            }
            return count
        }
    }

    companion object {
        const val STATE = 1
        const val CONTENT = 2
        const val SCROLL = 3
        const val WINDOWS = 4

        const val QUIET_MS = 150L
        const val WINDOW_QUIET_MS = 300L
        const val NOTHING_MS = 250L
        const val TICK_SPAN_MS = 500L
        const val TICK_WINDOW_MS = 800L
        const val TICK_MIN = 4
        const val TICK_JITTER_MS = 8L
        private const val TICKS = 128
        private const val BEATS = 3

        /** The packages whose own windows never put them in front: the status bar and shade, and the keyboard. */
        const val SYSTEM_UI = "com.android.systemui"

        /** Which view an event is about, as well as an event says without fetching the view: its window, class and kind of change. */
        fun key(windowId: Int, cls: CharSequence?, changes: Int): Int = (windowId * 31 + (cls?.hashCode() ?: 0)) * 31 + changes

        /** An indeterminate progress bar or spinner: Android gives a determinate one a range. */
        fun isSpinner(cls: CharSequence?, hasRange: Boolean): Boolean {
            if (hasRange || cls == null) return false
            val name = cls.toString()
            return name.endsWith("ProgressBar") || name.endsWith("ProgressIndicator")
        }
    }
}

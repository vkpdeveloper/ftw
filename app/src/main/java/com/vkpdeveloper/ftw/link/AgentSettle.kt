package com.vkpdeveloper.ftw.link

/**
 * When the screen counts as settled after an agent's action, from the
 * accessibility events that came after it. Free of Android, so the rules can
 * be tested over event traces (apps/desktop/bench/settle-sim.ts, rule D):
 *
 * - Only the app in front counts: the status bar, the keyboard and other apps
 *   don't. A new window from another app (a share sheet, a permission
 *   dialog, the app a link opened) puts that app in front.
 * - A view that keeps changing at a steady beat for over [TICK_SPAN_MS] is an
 *   animation (a clock, typing dots, a seek bar, a shimmer) and stops counting;
 *   transitions and scrolls end sooner.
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

    /** Whether [key]'s changes up to [t] came at a steady beat for over [TICK_SPAN_MS]. */
    private fun ticking(t: Long, key: Int): Boolean {
        val times = LongArray(TICKS)
        var n = 0
        val oldest = maxOf(0, ticks - TICKS)
        for (k in oldest until ticks) {
            val at = tickT[k % TICKS]
            if (tickKey[k % TICKS] == key && t - at <= TICK_WINDOW_MS) times[n++] = at
        }
        if (n < TICK_MIN || t - times[0] < TICK_SPAN_MS) return false
        var low = Long.MAX_VALUE
        var high = Long.MIN_VALUE
        for (k in 1 until n) {
            val gap = times[k] - times[k - 1]
            low = minOf(low, gap)
            high = maxOf(high, gap)
        }
        return high - low <= maxOf(TICK_JITTER_MS, low / 3)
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
        private var count = 0L

        @Synchronized
        fun add(t: Long, kind: Int, pkg: String?, key: Int) {
            val at = (count % size).toInt()
            times[at] = t
            kinds[at] = kind
            keys[at] = key
            pkgs[at] = pkg
            count++
        }

        /** Hands every event from number [from] on (the oldest kept, if older) to [each]; returns the number to go on from. */
        @Synchronized
        fun drain(from: Long, each: (t: Long, kind: Int, pkg: String?, key: Int) -> Unit): Long {
            for (seq in maxOf(from, count - size, 0L) until count) {
                val at = (seq % size).toInt()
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
        const val TICK_WINDOW_MS = 600L
        const val TICK_MIN = 4
        const val TICK_JITTER_MS = 8L
        private const val TICKS = 128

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

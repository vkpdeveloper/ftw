package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.LinkControl.Px

/**
 * Two fingers on the phone that follow a pinch on the computer
 * (`control.pinch`): both go down with the pinch, move apart or together
 * with each part the computer sends, and lift with its end, so the app
 * under them zooms as the person pinches, not once they stop.
 *
 * Like [LiveTouch] for one finger: each part plays over the time it took on
 * the computer, kept short, and faster while earlier parts still play
 * ([LiveTouch.segmentMs]). Both fingers move in the same part, so Android
 * sees them move together.
 */
internal class LivePinch(private val fingers: Fingers, private val now: () -> Long) {
    /** The phone's side: two fingers Android holds down between parts (Android 8+, [PhoneControlService.HeldFingers]). */
    interface Fingers {
        /** Puts two fingers down, at [a] and [b], and keeps them there. False when Android refused. */
        fun down(a: Px, b: Px): Boolean

        /**
         * Moves the held fingers along [a] and [b], each starting where that
         * finger is, together over [ms]; lifts both after when [lift].
         */
        fun move(a: List<Px>, b: List<Px>, ms: Long, lift: Boolean): Boolean

        /** Android cut the pinch off (a real finger on the phone, or another gesture): no finger is down anymore. */
        val broken: Boolean
    }

    /** Where both fingers are at one moment, ms since the press. */
    data class Two(val a: Px, val b: Px, val t: Long)

    /** Where the fingers are, while they are down. */
    var last: Pair<Px, Px>? = null
        private set
    private var lastT = 0L
    /** When what was sent so far ends playing on the phone. */
    private var playEnd = 0L

    val isDown: Boolean get() = last != null

    /** Both fingers go down, at [a] and [b]. */
    fun down(a: Px, b: Px): Boolean {
        if (!fingers.down(a, b)) {
            last = null
            return false
        }
        last = a to b
        lastT = 0L
        playEnd = now() + 1
        return true
    }

    /**
     * The fingers moved through [points] (ms since the press); [lift] when the
     * pinch ended. Repeats of where they are are left out. False when Android
     * refused, and no finger is down then.
     */
    fun move(points: List<Two>, lift: Boolean): Boolean {
        var from = last ?: return false
        var fresh = ArrayList<Two>(points.size)
        var prev = from
        for (p in points) {
            if (p.a == prev.first && p.b == prev.second) continue
            fresh += p
            prev = p.a to p.b
        }
        if (fresh.isEmpty() && !lift) return true
        if (fingers.broken) {
            // Cut off on the phone: what is left starts as a new pinch, and a lift has nothing to lift.
            val start = fresh.firstOrNull() ?: return end()
            if (lift && fresh.size == 1) return end()
            if (!down(start.a, start.b)) return false
            lastT = start.t
            from = start.a to start.b
            fresh = ArrayList(fresh.drop(1))
            if (fresh.isEmpty() && !lift) return true
        }
        val endT = fresh.lastOrNull()?.t?.coerceAtLeast(lastT) ?: lastT
        val time = now()
        val backlog = (playEnd - time).coerceAtLeast(0)
        val ms = LiveTouch.segmentMs(endT - lastT, backlog)
        val thinned = thin(fresh)
        val a = ArrayList<Px>(thinned.size + 1).apply {
            add(from.first)
            thinned.forEach { add(it.a) }
        }
        val b = ArrayList<Px>(thinned.size + 1).apply {
            add(from.second)
            thinned.forEach { add(it.b) }
        }
        val ok = fingers.move(a, b, ms, lift)
        playEnd = maxOf(time, playEnd) + ms
        lastT = endT
        last = if (lift || !ok) null else a.last() to b.last()
        return ok
    }

    private fun end(): Boolean {
        last = null
        return true
    }

    companion object {
        private fun thin(points: List<Two>): List<Two> {
            val most = LiveTouch.MAX_SEGMENT_POINTS
            if (points.size <= most) return points
            val step = (points.size - 1).toFloat() / (most - 1)
            return List(most) { points[(it * step).toInt().coerceAtMost(points.size - 1)] }
        }
    }
}

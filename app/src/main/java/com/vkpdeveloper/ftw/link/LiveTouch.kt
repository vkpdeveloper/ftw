package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.LinkControl.Px

/**
 * One finger on the phone that follows the computer's pointer while the
 * button is down (`control.touch`), instead of a whole touch replayed once it
 * comes up. The finger goes down with the press, moves with each part the
 * computer sends and lifts with the release, so the phone answers a press,
 * a drag or a long press as it happens.
 *
 * Each part moves the finger over the time it took on the computer, kept
 * short ([MAX_SEGMENT_MS]): Android plays the parts one after another, so a
 * part that came late would otherwise hold back every part after it. When
 * parts pile up, the next ones play faster until the finger has caught up
 * ([segmentMs]). A still finger needs no parts: Android keeps it down.
 */
internal class LiveTouch(private val finger: Finger, private val now: () -> Long) {
    /** The phone's side: a finger Android holds down between parts (Android 8+, [PhoneControlService.HeldFinger]). */
    interface Finger {
        /** Puts a finger down at [at] and keeps it there. False when Android refused. */
        fun down(at: Px): Boolean

        /** Moves the held finger along [path], which starts where it is, over [ms]; lifts it after when [lift]. */
        fun move(path: List<Px>, ms: Long, lift: Boolean): Boolean

        /** Android cut the touch off (a real finger on the phone, or another gesture): it is not down anymore. */
        val broken: Boolean
    }

    /** A point of the touch on the phone's screen, and ms since the press. */
    data class Timed(val at: Px, val t: Long)

    /** Where the finger is, while it is down. */
    var last: Px? = null
        private set
    private var lastT = 0L
    /** When what was sent so far ends playing on the phone. */
    private var playEnd = 0L

    val isDown: Boolean get() = last != null

    /** The finger goes down at [at]. */
    fun down(at: Px): Boolean {
        if (!finger.down(at)) {
            last = null
            return false
        }
        last = at
        lastT = 0L
        playEnd = now() + 1
        return true
    }

    /**
     * The pointer moved through [points] (ms since the press); [lift] when the
     * button came up. Repeats of where the finger is are left out. False when
     * Android refused, and the finger is up then.
     */
    fun move(points: List<Timed>, lift: Boolean): Boolean {
        var from = last ?: return false
        var fresh = ArrayList<Timed>(points.size)
        var prev = from
        for (p in points) {
            if (p.at == prev) continue
            fresh += p
            prev = p.at
        }
        if (fresh.isEmpty() && !lift) return true
        if (finger.broken) {
            // Cut off on the phone: what is left starts as a new finger, and a lift has nothing to lift.
            val start = fresh.firstOrNull() ?: return end()
            if (lift && fresh.size == 1) return end()
            if (!down(start.at)) return false
            lastT = start.t
            from = start.at
            fresh = ArrayList(fresh.drop(1))
            if (fresh.isEmpty() && !lift) return true
        }
        val endT = fresh.lastOrNull()?.t?.coerceAtLeast(lastT) ?: lastT
        val time = now()
        val backlog = (playEnd - time).coerceAtLeast(0)
        val ms = segmentMs(endT - lastT, backlog)
        val path = ArrayList<Px>(fresh.size + 1).apply {
            add(from)
            thin(fresh).forEach { add(it.at) }
        }
        val ok = finger.move(path, ms, lift)
        playEnd = maxOf(time, playEnd) + ms
        lastT = endT
        last = if (lift || !ok) null else path.last()
        return ok
    }

    private fun end(): Boolean {
        last = null
        return true
    }

    companion object {
        /** The longest one part plays: a pause before a move is no reason to play the move slowly. */
        const val MAX_SEGMENT_MS = 48L
        /** At most this many points a part, so one burst never makes a long path. */
        const val MAX_SEGMENT_POINTS = 60

        /**
         * How long a part that took [gapMs] on the computer plays, while what
         * was sent before still has [backlogMs] to play: as long as it took
         * (within [MAX_SEGMENT_MS]), and less while behind, though never under
         * half, so a fling keeps most of its speed.
         */
        fun segmentMs(gapMs: Long, backlogMs: Long): Long {
            val real = gapMs.coerceIn(1, MAX_SEGMENT_MS)
            return maxOf((real + 1) / 2, real - backlogMs.coerceAtLeast(0)).coerceAtLeast(1)
        }

        private fun thin(points: List<Timed>): List<Timed> {
            if (points.size <= MAX_SEGMENT_POINTS) return points
            val step = (points.size - 1).toFloat() / (MAX_SEGMENT_POINTS - 1)
            return List(MAX_SEGMENT_POINTS) { points[(it * step).toInt().coerceAtMost(points.size - 1)] }
        }
    }
}

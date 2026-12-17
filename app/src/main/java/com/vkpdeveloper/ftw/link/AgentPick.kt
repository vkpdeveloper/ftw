package com.vkpdeveloper.ftw.link

import kotlin.math.abs
import kotlin.math.floor

/**
 * How `set` steps a number wheel or picker to a value, free of Android so it
 * can be tested: reading a number out of a picker's text, telling a match,
 * which way to step, and when to give up. [Walk] learns from each step which
 * way the wheel's numbers go and whether it wraps, and takes the shortest way
 * once it knows the wheel's ends.
 */
internal object AgentPick {
    /** Steps one `set` takes at most. */
    const val MAX_STEPS = 200
    /** How long one `set` steps at most. */
    const val MAX_MS = 8_000L
    /** A wheel of words is stepped forward this many times at most, then back. */
    const val TEXT_STEPS = 60

    private const val EPS = 1e-6
    private val NUMBER = Regex("-?\\d+(?:\\.\\d+)?")

    /** Rows one burst of a wheel's own scroll actions moves it at most ([Walk.burstRows]). */
    const val MAX_BURST_ROWS = 60

    /** Rows one drag moves a wheel at most, however many it shows. */
    const val MAX_DRAG_ROWS = 4

    /**
     * How many rows one drag should move a wheel that shows [shown] rows, with
     * [left] rows still to go: all but one of them, so a drag that goes a row
     * too far doesn't pass the value, and no more than fit in the wheel.
     */
    fun dragRows(left: Int, shown: Int): Int =
        if (left < 3) 1 else minOf(left - 1, maxOf(1, shown - 1), MAX_DRAG_ROWS)

    /** The first number in [text]: "05" is 5, "5 min" is 5, "-3" is -3; null with none. */
    fun number(text: String?): Double? = text?.let { NUMBER.find(it)?.value?.toDoubleOrNull() }

    /** [value] as a number when it is only a number ("05", "-3", "7.5"), else null. */
    fun numberOnly(value: String): Double? {
        val t = value.trim()
        return if (NUMBER.matchEntire(t) != null) t.toDoubleOrNull() else null
    }

    /** Whether a picker showing [current] shows [value]: the same number, or the same words, any case. */
    fun matches(current: String?, value: String): Boolean {
        if (current == null) return false
        val want = numberOnly(value)
        if (want != null) {
            val now = number(current)
            if (now != null) return abs(now - want) < EPS
        }
        return current.trim().equals(value.trim(), ignoreCase = true)
    }

    /** A number as a picker or slider would show it: 5 rather than 5.0. */
    fun format(value: Double): String =
        if (value.isFinite() && value == floor(value) && abs(value) < 1e15) value.toLong().toString() else value.toString()

    /**
     * The shortest way from [current] to [want] on a wheel from [lo] to [hi]
     * that wraps, in steps of [step]: 1 up, -1 down, 0 when already there.
     */
    fun shortest(current: Double, want: Double, lo: Double, hi: Double, step: Double): Int {
        val span = hi - lo + step
        if (span <= EPS) return if (want > current) 1 else if (want < current) -1 else 0
        val up = ((want - current) % span + span) % span
        val down = ((current - want) % span + span) % span
        return when {
            up < EPS || down < EPS -> 0
            up <= down -> 1
            else -> -1
        }
    }

    /**
     * The ends of a wheel that wraps, from the numbers it shows in a row
     * (top to bottom, or left to right): 58, 59, 0, 1 wraps from 59 to 0 in
     * steps of 1. Null unless every gap but one is the same way and one gap
     * breaks it.
     */
    fun wrapOf(rows: List<Double>): Wrap? {
        if (rows.size < 3) return null
        val gaps = rows.zipWithNext { a, b -> b - a }
        if (gaps.any { abs(it) < EPS }) return null
        val breakAt = gaps.indices.maxByOrNull { abs(gaps[it]) } ?: return null
        val others = gaps.filterIndexed { k, _ -> k != breakAt }
        val rising = others.first() > 0
        if (others.any { (it > 0) != rising } || (gaps[breakAt] > 0) == rising) return null
        val step = others.minOf { abs(it) }
        if (abs(gaps[breakAt]) <= step) return null
        val before = rows[breakAt]
        val after = rows[breakAt + 1]
        return if (rising) Wrap(lo = after, hi = before, step = step) else Wrap(lo = before, hi = after, step = step)
    }

    /** A wheel's ends and its step, once known. */
    data class Wrap(val lo: Double, val hi: Double, val step: Double)

    enum class Move { FORWARD, BACKWARD, DONE, STUCK }

    /**
     * One `set` on one wheel: [next] is told what the wheel shows, first and
     * after each step that changed it, and says what to do; [blocked] when a
     * step didn't move it. The first two steps go the same way, to learn
     * which way forward goes (a step that jumps the other way and further is
     * the wheel wrapping from one end to the other), then it heads for the
     * value, the shortest way once it knows the wheel wraps. [lo] and [hi] are
     * the ends, when the view says them.
     */
    class Walk(private val want: String, private var lo: Double? = null, private var hi: Double? = null) {
        private val target = numberOnly(want)
        private var wraps = false
        private var step: Double? = null
        private var forwardUp = true
        private var sure = false
        /** The first step, until a second one says which way the wheel goes. */
        private var probe: Pair<Double, Double>? = null
        private var turned = false
        private var crossed = false
        private var last: Move? = null
        private var previous: Double? = null
        private val seen = HashSet<String>()
        private var forwardWords = 0
        private var backWords = 0
        private var wordsBack = false

        /** Steps asked for so far. */
        var steps = 0
            private set

        /** Forgets which way the wheel goes, once it is stepped another way (a drag in place of its own scroll). */
        fun relearn() {
            forwardUp = true
            sure = false
            probe = null
            seen.clear()
        }

        /** What to do with the wheel showing [current]; [rows] are what its rows show, in order, where a wrap may show. */
        fun next(current: String, rows: List<String> = emptyList()): Move {
            if (matches(current, want)) return Move.DONE
            if (steps >= MAX_STEPS) return Move.STUCK
            val now = number(current)
            val move = if (target != null && now != null) numeric(now, target, rows) else words()
            if (move == Move.STUCK) return move
            if (move != last) seen.clear()
            if (!seen.add(current.trim().lowercase())) {
                // Back where it was without a turn: a full way round, or a wheel of words gone past its end.
                if (target == null || now == null) {
                    if (wordsBack) return Move.STUCK
                    wordsBack = true
                    seen.clear()
                    seen.add(current.trim().lowercase())
                    return take(Move.BACKWARD)
                }
                return Move.STUCK
            }
            return take(move)
        }

        /**
         * Rows from [current] to the value along the way [next] last chose,
         * once a step's size and the wheel's way are known and that way gets
         * there without going round an end; else 1.
         */
        fun rowsLeft(current: String): Int {
            val now = number(current) ?: return 1
            val want = target ?: return 1
            val size = step ?: return 1
            val way = last ?: return 1
            if (!sure || size <= EPS || way == Move.DONE || way == Move.STUCK) return 1
            val up = (way == Move.FORWARD) == forwardUp
            if (up != (want > now)) return 1
            return maxOf(1, Math.round(abs(want - now) / size).toInt())
        }

        /**
         * Rows one burst of the wheel's own scroll actions should move it from
         * [current], along the way [next] last chose. Each action moves it
         * exactly a row, so the whole way to the value goes in one burst; on
         * the way round the end of a wheel that wraps, the burst stops at that
         * end, so the jump over it is a step of its own (which keeps [Walk]
         * learning the ends right). 1 until a step's size and the wheel's way
         * are known; at most [MAX_BURST_ROWS].
         */
        fun burstRows(current: String): Int {
            val now = number(current) ?: return 1
            val want = target ?: return 1
            val size = step ?: return 1
            val way = last ?: return 1
            if (!sure || size <= EPS || way == Move.DONE || way == Move.STUCK) return 1
            val up = (way == Move.FORWARD) == forwardUp
            val to = when {
                up == (want > now) -> want
                !wraps -> return 1
                up -> hi ?: return 1
                else -> lo ?: return 1
            }
            return Math.round(abs(to - now) / size).toInt().coerceIn(1, MAX_BURST_ROWS)
        }

        /** Rows the wheel moved from showing [from] to showing [to], once a step's size is known; else null. */
        fun rowsMoved(from: String, to: String): Int? {
            val a = number(from) ?: return null
            val b = number(to) ?: return null
            val size = step ?: return null
            if (size <= EPS) return null
            return Math.round(abs(b - a) / size).toInt()
        }

        /**
         * The last step didn't move the wheel: an end of one that doesn't
         * wrap. True when that says which way to go instead; false when the
         * value is past that end.
         */
        fun blocked(): Boolean {
            val way = last ?: return false
            if (target == null || previous == null) {
                if (wordsBack) return false
                wordsBack = true
                return true
            }
            val first = probe
            if (first != null) {
                probe = null
                sure = true
                step = abs(first.second - first.first)
                forwardUp = (first.second > first.first) == (way == Move.FORWARD)
                return true
            }
            if (sure || turned) return false
            turned = true
            forwardUp = !forwardUp
            return true
        }

        private fun take(move: Move): Move {
            last = move
            steps++
            return move
        }

        private fun words(): Move {
            previous = null
            if (!wordsBack && forwardWords >= TEXT_STEPS) wordsBack = true
            if (wordsBack) {
                if (backWords >= 2 * TEXT_STEPS) return Move.STUCK
                backWords++
                return Move.BACKWARD
            }
            forwardWords++
            return Move.FORWARD
        }

        private fun numeric(now: Double, want: Double, rows: List<String>): Move {
            val before = previous
            val way = last
            previous = now
            if (!wraps) wrapOf(rows.mapNotNull { number(it) })?.let { learnWrap(it.lo, it.hi, it.step) }
            lo?.let { if (want < it - EPS) return Move.STUCK }
            hi?.let { if (want > it + EPS) return Move.STUCK }
            if (before != null && (way == Move.FORWARD || way == Move.BACKWARD) && abs(now - before) > EPS) {
                learn(before, now, way == Move.FORWARD, want)
            }
            if (crossed) return Move.STUCK
            if (probe != null && way != null) return way
            val low = lo
            val high = hi
            val up = if (wraps && low != null && high != null) {
                shortest(now, want, low, high, step ?: 1.0) > 0
            } else {
                want > now
            }
            return if (up == forwardUp) Move.FORWARD else Move.BACKWARD
        }

        /** What one step [forward] (or back) from [from] to [to] says about the wheel. */
        private fun learn(from: Double, to: Double, forward: Boolean, want: Double) {
            val change = to - from
            val size = abs(change)
            if (!sure) {
                val first = probe
                if (first == null) {
                    probe = from to to
                    return
                }
                probe = null
                sure = true
                val firstChange = first.second - first.first
                if ((firstChange > 0) == (change > 0)) {
                    step = minOf(abs(firstChange), size)
                    forwardUp = (change > 0) == forward
                    if (passed(from, to, want)) crossed = true
                } else if (abs(firstChange) > size) {
                    // The first step jumped from one end to the other.
                    step = size
                    forwardUp = (change > 0) == forward
                    wrapped(first.first, first.second, goingUp = change > 0)
                    if (passed(from, to, want)) crossed = true
                } else {
                    // This one did.
                    step = abs(firstChange)
                    forwardUp = (firstChange > 0) == forward
                    wrapped(from, to, goingUp = firstChange > 0)
                }
                return
            }
            val known = step
            val meantUp = forward == forwardUp
            when {
                (change > 0) == meantUp -> {
                    step = minOf(known ?: size, size)
                    if (passed(from, to, want)) crossed = true
                }
                known != null && size > known * 1.5 -> wrapped(from, to, goingUp = meantUp)
                else -> {
                    // A small step the other way: forward goes the other way round.
                    forwardUp = !forwardUp
                    step = minOf(known ?: size, size)
                    if (passed(from, to, want)) crossed = true
                }
            }
        }

        /** A step from [from] to [to] that jumped from one end to the other, while the numbers went up when [goingUp]. */
        private fun wrapped(from: Double, to: Double, goingUp: Boolean) {
            if (goingUp) learnWrap(lo = to, hi = from, step = step) else learnWrap(lo = from, hi = to, step = step)
        }

        private fun learnWrap(lo: Double, hi: Double, step: Double?) {
            if (hi <= lo) return
            this.lo = lo
            this.hi = hi
            if (step != null) this.step = minOf(this.step ?: step, step)
            wraps = true
        }

        /** Whether [want] lies strictly between [from] and [to]: a wheel whose steps skip it. */
        private fun passed(from: Double, to: Double, want: Double): Boolean =
            (from < want - EPS && want + EPS < to) || (to < want - EPS && want + EPS < from)
    }
}

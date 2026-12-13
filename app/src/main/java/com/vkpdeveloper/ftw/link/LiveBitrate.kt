package com.vkpdeveloper.ftw.link

import kotlin.math.roundToInt

/**
 * Adaptive mirror quality: the bit rate the screen encoder runs at, at or
 * below what the computer asked for (the ceiling), so the mirror stays quick
 * on weak Wi-Fi or Tailscale and sharp on a good link. Pure; the drain thread
 * feeds it every frame and applies [rate] to the running encoder.
 *
 * It watches what waits for an ack, in windows of [WINDOW_MS]. A link that
 * keeps up empties between acks, so the least that waited before any frame of
 * a window is video queued on the way; key frames and the 32 KB ack step only
 * make short peaks, which the least leaves out. A frame [LiveVideoGate] held
 * back, or one the outbox had no room for, counts as behind outright.
 *
 * Behind: down at once (to [DOWN_DROP] after a dropped frame, to [DOWN_QUEUE]
 * for a queue that stays), then at most once per [DOWN_GAP_MS]. Kept up, while
 * the stream used at least [BUSY_PERCENT]% of its rate, for [UP_WINDOWS]
 * windows in a row and [HOLD_MS] after the last step down: up by [UP].
 *
 * A mostly still screen (taps on a quiet app) seldom uses that much, so on its
 * own it would leave the rate wherever a burst of trouble left it, often the
 * floor, for the whole share. So a queue that stays empty for
 * [QUIET_UP_WINDOWS] windows also steps up by [UP], more slowly, but only to
 * [DOWN_QUEUE] of where the last trouble began ([trouble]), not past it: a
 * still screen cannot show that the link carries more. That cap is kept
 * until busy windows climb past it, or until [forgetMs] passes with no step
 * down; each time trouble comes back at or near the same rate, [forgetMs]
 * doubles (to [MAX_FORGET_MS]), so a link that really is weak is not probed
 * over and over. Never above the ceiling, never below [floor].
 *
 * Only for a computer that lists [FEATURE] and `liveAck` ([on]); older
 * computers get the bit rate they asked for, as before.
 */
internal class LiveBitrate {
    /** The share of the ceiling the encoder runs at, 0..1. Kept across a new size or ceiling. */
    var level = 1.0
        private set

    private var windowStart = NONE
    private var least = Long.MAX_VALUE
    private var bytes = 0L
    private var dropped = false
    /** Windows in a row with the queue under the low mark, and those of them that used the rate. */
    private var clean = 0
    private var busy = 0
    private var lastDown = NONE

    /** The level the last trouble began at (the first step down after a calm spell); 0 for none. */
    var trouble = 0.0
        private set
    /** How long [trouble] caps a quiet climb after the last step down. */
    var forgetMs = FORGET_MS
        private set

    /**
     * Starts at [rate] under [ceiling] instead of at the ceiling, as for a
     * relayed link ([startRate]); it climbs back as the link keeps up. Before
     * the first frame; anything not under the ceiling changes nothing.
     */
    fun startAt(rate: Int, ceiling: Int) {
        if (ceiling <= 0 || rate <= 0 || rate >= ceiling) return
        level = rate.coerceAtLeast(floor(ceiling)).toDouble() / ceiling
    }

    /** The bit rate to run at under [ceiling]. */
    fun rate(ceiling: Int): Int {
        if (ceiling <= 0) return ceiling
        return (ceiling * level).roundToInt().coerceIn(floor(ceiling), ceiling)
    }

    /**
     * One encoded frame (not parameter sets): [unacked] bytes waited for an ack
     * when it came, [sent] bytes of it went out, [dropped] when it was held back
     * or cut short. Returns true when [rate] for [ceiling] changed.
     */
    fun frame(nowMs: Long, unacked: Long, sent: Int, dropped: Boolean, ceiling: Int, targets: LiveTargets = LiveTargets.NORMAL): Boolean {
        if (windowStart == NONE) windowStart = nowMs
        least = minOf(least, unacked)
        bytes += sent.coerceAtLeast(0)
        if (dropped) this.dropped = true
        val span = nowMs - windowStart
        if (span < WINDOW_MS) return false

        val before = rate(ceiling)
        val wasDropped = this.dropped
        val queued = least
        val used = bytes * 8 * 1000 * 100 >= before.toLong() * span * BUSY_PERCENT
        windowStart = nowMs
        least = Long.MAX_VALUE
        bytes = 0
        this.dropped = false

        val bottom = if (ceiling > 0) floor(ceiling).toDouble() / ceiling else 1.0
        when {
            wasDropped || queued > high(before, targets.highMs) -> {
                clean = 0
                busy = 0
                if (lastDown == NONE || nowMs - lastDown >= DOWN_GAP_MS) {
                    if (lastDown == NONE || nowMs - lastDown >= CALM_MS) troubleBegins(level)
                    level = maxOf(bottom, level * if (wasDropped) DOWN_DROP else DOWN_QUEUE)
                    lastDown = nowMs
                }
            }
            queued <= low(before, targets.lowMs) -> {
                clean++
                if (used) busy++
                val held = lastDown != NONE && nowMs - lastDown < HOLD_MS
                if (!held && busy >= UP_WINDOWS) {
                    level = minOf(1.0, level * UP)
                    // The link carried more than where the trouble began: it no longer caps anything.
                    if (trouble > 0 && level >= trouble) {
                        trouble = 0.0
                        forgetMs = FORGET_MS
                    }
                    clean = 0
                    busy = 0
                } else if (!held && clean >= QUIET_UP_WINDOWS) {
                    level = minOf(level * UP, quietCap(nowMs)).coerceAtLeast(level)
                    clean = 0
                    busy = 0
                }
            }
            // Some queue, not much: hold where it is.
            else -> {
                clean = 0
                busy = 0
            }
        }
        return rate(ceiling) != before
    }

    /**
     * A step down after a calm spell: trouble begins at [at]. Trouble again at
     * or near the level it last began at, after the cap on a quiet climb was
     * forgotten, keeps the next cap longer.
     */
    private fun troubleBegins(at: Double) {
        if (trouble > 0 && at >= trouble * AGAIN) forgetMs = minOf(forgetMs * 2, MAX_FORGET_MS)
        trouble = at
    }

    /** How high a quiet climb may go at [nowMs]: under where the trouble began while that is remembered, else the ceiling. */
    private fun quietCap(nowMs: Long): Double =
        if (trouble > 0 && lastDown != NONE && nowMs - lastDown < forgetMs) minOf(1.0, trouble * DOWN_QUEUE) else 1.0

    companion object {
        /** `hello.features` of a computer that wants the phone to adapt the mirror's bit rate. */
        const val FEATURE = "adaptiveBitrate"

        const val WINDOW_MS = 500L
        const val DOWN_QUEUE = 0.75
        const val DOWN_DROP = 0.6
        const val DOWN_GAP_MS = 1_500L
        const val UP = 1.15
        const val UP_WINDOWS = 4
        const val HOLD_MS = 4_000L
        const val BUSY_PERCENT = 40
        /** Windows in a row with an empty queue before a still screen steps up: 3 s. */
        const val QUIET_UP_WINDOWS = 6
        /** A step down this long after the last one begins new trouble. */
        const val CALM_MS = 10_000L
        /** How long the level trouble began at caps a quiet climb, at first; doubled each time it comes back. */
        const val FORGET_MS = 20_000L
        const val MAX_FORGET_MS = 320_000L
        /** Trouble that begins at this share of where it last began, or higher, is the same trouble back. */
        const val AGAIN = 0.9
        /** The lowest it goes: an eighth of the ceiling, and not under this. */
        const val MIN_RATE = 500_000

        private const val NONE = Long.MIN_VALUE

        /** Adapt only for a computer that asks for it and acks often enough to judge the link by. */
        fun on(features: Set<String>): Boolean = FEATURE in features && LiveVideoGate.FEATURE in features

        fun floor(ceiling: Int): Int = minOf(ceiling, maxOf(MIN_RATE, ceiling / 8))

        /**
         * The rate a share starts at under [ceiling]: the computer's [asked]
         * start (screen.start `startBitrate`, sent over a relayed link), kept
         * to [floor] and under the ceiling, when [adaptive] can climb back
         * from it; otherwise the ceiling, as before.
         */
        fun startRate(ceiling: Int, asked: Int, adaptive: Boolean): Int {
            if (!adaptive || ceiling <= 0 || asked <= 0 || asked >= ceiling) return ceiling
            return asked.coerceAtLeast(floor(ceiling))
        }

        /** The usual targets ([LiveTargets.NORMAL]); tighter while the person controls the phone. */
        const val HIGH_MS = 150L
        const val LOW_MS = 80L

        /** A queue that stays above this, about [ms] of video (at least 48 KB), is the link falling behind. */
        fun high(rate: Int, ms: Long = HIGH_MS): Long = maxOf(LiveVideoGate.LIVE_ACK_EVERY * 3 / 2, rate.toLong() / 8 * ms / 1000)

        /** Under this, about [ms] of video or one ack step, the link keeps up. */
        fun low(rate: Int, ms: Long = LOW_MS): Long = maxOf(LiveVideoGate.LIVE_ACK_EVERY, rate.toLong() / 8 * ms / 1000)
    }
}

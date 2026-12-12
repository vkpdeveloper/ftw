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
 * windows in a row and [HOLD_MS] after the last step down: up by [UP]. A still
 * screen sends little and says nothing about the link, so it neither raises
 * nor lowers it. Never above the ceiling, never below [floor].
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
    private var clean = 0
    private var lastDown = NONE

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
                if (lastDown == NONE || nowMs - lastDown >= DOWN_GAP_MS) {
                    level = maxOf(bottom, level * if (wasDropped) DOWN_DROP else DOWN_QUEUE)
                    lastDown = nowMs
                }
            }
            queued <= low(before, targets.lowMs) -> {
                if (!used) return false
                clean++
                if (clean >= UP_WINDOWS && (lastDown == NONE || nowMs - lastDown >= HOLD_MS)) {
                    level = minOf(1.0, level * UP)
                    clean = 0
                }
            }
            // Some queue, not much: hold where it is.
            else -> clean = 0
        }
        return rate(ceiling) != before
    }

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

package com.vkpdeveloper.ftw.link

import org.json.JSONObject

/**
 * The screen encoder's numbers for the computer's delay panel, sent as
 * `screen.stats` every [everyMs] while the computer asked for them
 * (`screen.set` with `stats: true`, echoed in the reply). Older computers
 * never ask, so nothing is sent to them. Kept small: the encoder's bit rate
 * now, frames out of the encoder and frames held back for a slow link since
 * the last message, and video waiting for an ack. On the drain thread.
 */
internal class ScreenStats(private val everyMs: Long = EVERY_MS) {
    private var since = NONE
    private var frames = 0
    private var dropped = 0

    /** One encoded frame (not parameter sets); [dropped] when it was held back or cut short. */
    fun frame(dropped: Boolean) {
        if (since == NONE) return
        frames++
        if (dropped) this.dropped++
    }

    /**
     * The message to send at [nowMs], or null until [everyMs] passed since the
     * last one (or since asked: the first call only starts counting).
     */
    fun due(nowMs: Long, bitrate: Int, unacked: Long): JSONObject? {
        if (since == NONE) {
            since = nowMs
            frames = 0
            dropped = 0
            return null
        }
        val span = nowMs - since
        if (span < everyMs) return null
        val message = JSONObject()
            .put("t", TYPE)
            .put("bitrate", bitrate)
            .put("frames", frames)
            .put("dropped", dropped)
            .put("ms", span)
            .put("unacked", unacked.coerceAtLeast(0))
        since = nowMs
        frames = 0
        dropped = 0
        return message
    }

    /** Asked to stop: the next ask starts counting afresh. */
    fun reset() {
        since = NONE
    }

    companion object {
        const val TYPE = "screen.stats"
        /** The `screen.set` field that asks for them, echoed in its reply by phones that send them. */
        const val PARAM = "stats"
        const val EVERY_MS = 2_000L
        private const val NONE = Long.MIN_VALUE
    }
}

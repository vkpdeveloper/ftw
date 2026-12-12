package com.vkpdeveloper.ftw.link

import org.json.JSONObject

/**
 * Whether the screen stream's presentation times are on the phone's own
 * monotonic clock ([System.nanoTime]), as a surface encoder fed by a virtual
 * display gives them. While they are, the phone can answer a `control.touch`
 * press asked with `time: true` with `ptsUs`: when the finger went down, on
 * the stream's clock. The computer's delay readout then knows the first
 * picture captured after the touch. Checked on each frame the encoder gives
 * out, whose time is a little before now; on any other clock no `ptsUs` goes.
 */
internal class StreamClock {
    @Volatile private var agrees = false

    /** The encoder gave out a frame of [ptsUs] at [nowUs]. On the drain thread. */
    fun saw(ptsUs: Long, nowUs: Long) {
        agrees = ptsUs > 0 && nowUs - ptsUs in MIN_SKEW_US..MAX_SKEW_US
    }

    /** [nowUs] on the stream's clock, or null while its times are on another clock. */
    fun stamp(nowUs: Long): Long? = if (agrees) nowUs else null

    companion object {
        /** A frame's time may be a hair ahead of the drain thread's clock read. */
        const val MIN_SKEW_US = -50_000L
        /** Encoding and the wait for the drain thread take well under this. */
        const val MAX_SKEW_US = 2_000_000L

        /** Now, on the clock the encoder's times are on. */
        fun nowUs(): Long = System.nanoTime() / 1000

        /** The answer to a `control.touch` press: `ptsUs` only when the computer [asked] and the phone knows it. */
        fun touchReply(stampUs: Long?, asked: Boolean): JSONObject {
            val reply = JSONObject()
            if (asked && stampUs != null) reply.put("ptsUs", stampUs)
            return reply
        }
    }
}

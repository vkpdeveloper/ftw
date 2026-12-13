package com.vkpdeveloper.ftw.link

import org.json.JSONArray
import org.json.JSONObject

/**
 * The screen encoder's numbers for the computer's delay panel, sent as
 * `screen.stats` every [everyMs] while the computer asked for them
 * (`screen.set` with `stats: true`, echoed in the reply). Older computers
 * never ask, so nothing is sent to them. Kept small: the encoder's bit rate
 * now, frames out of the encoder and frames held back for a slow link since
 * the last message, and video waiting for an ack. Newer phones add what
 * keeps the phone's Wi-Fi awake ([Radio]), so the panel can tell a slow link
 * from a phone whose Wi-Fi dozes. On the drain thread.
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
     * What keeps the phone's Wi-Fi awake: [nudge], [RadioAwake] sends now;
     * [wifiLock], the Wi-Fi locks held ([LiveWifi.heldModes]); [inFront], ftw
     * is in front with the screen on, as Android's low-latency lock needs.
     */
    data class Radio(val nudge: Boolean, val wifiLock: List<String>, val inFront: Boolean)

    /**
     * The message to send at [nowMs], or null until [everyMs] passed since the
     * last one (or since asked: the first call only starts counting). [radio]
     * is read only when one is sent.
     */
    fun due(nowMs: Long, bitrate: Int, unacked: Long, radio: (() -> Radio)? = null): JSONObject? {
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
        radio?.invoke()?.let { r ->
            message.put("nudge", r.nudge).put("wifiLock", JSONArray(r.wifiLock)).put("inFront", r.inFront)
        }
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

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
 * from a phone whose Wi-Fi dozes, and which network the phone is on, and
 * whether the picture waits ([Video]), so it can tell a still screen from a
 * stuck one. On the drain thread.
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
    data class Radio(
        val nudge: Boolean,
        val wifiLock: List<String>,
        val inFront: Boolean,
        /** The network the phone is on ([PhoneLan.network]): wifi, mobile, other; null to leave it out. */
        val network: String? = null,
        /** Its Wi-Fi signal in dBm, when known. */
        val rssi: Int? = null,
    )

    /**
     * Whether the picture is stuck or the screen is just still: [idleMs], how
     * long the encoder has given nothing ([KeyStall.idleMs]); [held], frames
     * are held back now, behind or waiting for a key frame ([LiveVideoGate.held]).
     */
    data class Video(val idleMs: Long?, val held: Boolean)

    /**
     * The message to send at [nowMs], or null until [everyMs] passed since the
     * last one (or since asked: the first call only starts counting). [radio]
     * and [video] are read only when one is sent. [radio] stays last, so a
     * trailing lambda is still the radio.
     */
    fun due(nowMs: Long, bitrate: Int, unacked: Long, video: (() -> Video)? = null, radio: (() -> Radio)? = null): JSONObject? {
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
            r.network?.let { message.put("net", it) }
            r.rssi?.let { message.put("rssi", it) }
        }
        video?.invoke()?.let { v ->
            v.idleMs?.let { message.put("idleMs", it.coerceAtLeast(0)) }
            message.put("held", v.held)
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

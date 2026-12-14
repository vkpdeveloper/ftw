package com.vkpdeveloper.ftw.link

import org.json.JSONObject

/**
 * Keeps the phone's Wi-Fi radio awake while the person controls it from the
 * computer, so a tap reaches the phone at once.
 *
 * Between packets a phone's Wi-Fi dozes: the access point holds what comes
 * for it (a tap, the computer's acks) until the phone next wakes, often 50 to
 * 100 ms later. Android's low-latency Wi-Fi lock ([LiveWifi]) stops that only
 * while ftw itself is in front with the screen on, never while the person
 * works in other apps, and the high-performance lock is deprecated on recent
 * Android. What does keep it awake is the phone sending: a phone that
 * sent a moment ago stays awake a little while for the answer. A busy screen
 * sends frames all the time, but a still one only every second. So while the
 * share is interactive ([LiveTargets]) and for [lingerMs] after, the phone
 * sends a tiny [TYPE] event whenever nothing else went out for [everyMs]; the
 * computer ignores it. Newer computers count only presses, drags, scrolls and
 * keys as interactive, not the pointer resting or moving over the mirror, and
 * end it 1.5 s after the last. Only to a computer that lists [FEATURE]. Pure;
 * the drain thread asks it every turn (at least every 20 ms).
 */
internal class RadioAwake(private val everyMs: Long = EVERY_MS, private val lingerMs: Long = LINGER_MS) {
    private var until = NONE
    private var last = NONE

    /** Whether it keeps the radio awake now, as of the last [due]. */
    var on = false
        private set

    /**
     * True when a nudge should go out now. [interactive]: the person controls
     * the phone from the computer now; [allowed]: the computer lists [FEATURE].
     */
    fun due(nowMs: Long, interactive: Boolean, allowed: Boolean): Boolean {
        if (!allowed) {
            until = NONE
            on = false
            return false
        }
        if (interactive) until = nowMs + lingerMs
        on = until != NONE && nowMs < until
        if (!on) return false
        if (last != NONE && nowMs - last < everyMs) return false
        last = nowMs
        return true
    }

    /** Something else went out to the computer at [nowMs] (a video frame): no nudge is needed for [everyMs]. */
    fun sent(nowMs: Long) {
        last = nowMs
    }

    companion object {
        /** `hello.features` of a computer that takes [TYPE] and ignores it. */
        const val FEATURE = "mirror.nudge"
        const val TYPE = "screen.nudge"
        /** Under any doze timeout seen on phones, with the drain thread's 20 ms turns on top. */
        const val EVERY_MS = 30L
        /** After the person stops, a little longer: they often tap again after a look. Each nudge costs the radio, so not long. */
        const val LINGER_MS = 1_500L
        private const val NONE = Long.MIN_VALUE

        fun message(): JSONObject = JSONObject().put("t", TYPE)
    }
}

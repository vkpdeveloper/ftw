package com.vkpdeveloper.ftw.link

/**
 * How much video a screen share lets wait for an ack, in milliseconds of video
 * at the rate the encoder runs at: past [dropMs] [LiveVideoGate] drops frames,
 * and [LiveBitrate] steps the rate down for a queue that stays above [highMs]
 * and may step it up while it stays under [lowMs].
 *
 * [NORMAL] while the computer only watches. [INTERACTIVE] while the person on
 * the computer controls the phone with the pointer on the mirror (`screen.set`
 * with [PARAM], only from a computer that saw [FEATURE] in the phone's hello):
 * less waits, so a tap shows sooner, at the cost of a lower rate on a weak link.
 * Under each, the byte floors of the ack step still hold, so at low rates the
 * two come out the same.
 */
internal data class LiveTargets(val dropMs: Long, val highMs: Long, val lowMs: Long) {
    companion object {
        /** `hello.features` of a phone that takes [PARAM] in `screen.set`. */
        const val FEATURE = "interactiveVideo"
        const val PARAM = "interactive"

        val NORMAL = LiveTargets(LiveVideoGate.WINDOW_MS, LiveBitrate.HIGH_MS, LiveBitrate.LOW_MS)
        val INTERACTIVE = LiveTargets(dropMs = 225, highMs = 100, lowMs = 50)

        fun of(interactive: Boolean): LiveTargets = if (interactive) INTERACTIVE else NORMAL
    }
}

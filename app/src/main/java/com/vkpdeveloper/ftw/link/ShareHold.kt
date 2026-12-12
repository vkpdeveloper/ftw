package com.vkpdeveloper.ftw.link

/**
 * `screenResume`: the rules for keeping a screen share through a short drop
 * of its connection (a Wi-Fi blip, a new address), so the computer can pick
 * it up again without a new consent on the phone. [ScreenMirror] does the
 * Android side; this holds only the decisions, so they can be tested.
 *
 * A share is held only for a computer that listed [FEATURE] in its hello,
 * only for [HOLD_MS], and only that same computer may resume it: the same
 * paired key, which the Noise handshake of its new connection proved
 * ([LinkConnection.fingerprint]), asking for the stream it had. While held,
 * nothing is captured or sent, and control and sound are off.
 */
internal class ShareHold(private val holdMs: Long = HOLD_MS) {
    /** The share's computer, its stream, when the hold runs out, and whether it controlled the phone when it dropped. */
    data class Held(val fingerprint: String, val stream: Int, val until: Long, val control: Boolean)

    private var held: Held? = null

    val holding: Boolean @Synchronized get() = held != null

    /** The computer the held share waits for, or null. */
    val fingerprint: String? @Synchronized get() = held?.fingerprint

    /**
     * The connection carrying the share closed. True when the share is held
     * now; false when it stops as before (a computer that can't resume, or
     * one already held).
     */
    @Synchronized
    fun hold(fingerprint: String, features: Set<String>, stream: Int, control: Boolean, now: Long): Boolean {
        if (held != null || !resumes(features) || fingerprint.isEmpty()) return false
        held = Held(fingerprint, stream, now + holdMs, control)
        return true
    }

    /** The hold ran out: the share stops. */
    @Synchronized
    fun expired(now: Long): Boolean = held?.let { now >= it.until } ?: false

    /** A computer connected while the share is held: true when it is another computer, and the share stops. */
    @Synchronized
    fun otherComputer(fingerprint: String): Boolean = held?.let { it.fingerprint != fingerprint } ?: false

    /**
     * `screen.resume` from [fingerprint] for [stream]: the hold ends and the
     * share goes on. Anything else (no hold, another computer, another
     * stream, too late) is refused alike, so nothing is told about a share
     * that is not this computer's.
     */
    @Synchronized
    fun resume(fingerprint: String, stream: Int?, now: Long): Held {
        val h = held ?: throw LinkError.notFound(NOTHING)
        if (h.fingerprint != fingerprint || stream != h.stream || now >= h.until) throw LinkError.notFound(NOTHING)
        held = null
        return h
    }

    @Synchronized
    fun clear() {
        held = null
    }

    companion object {
        const val FEATURE = "screenResume"
        const val REQUEST = "screen.resume"

        /** How long a held share waits for its computer. */
        const val HOLD_MS = 25_000L

        const val NOTHING = "There is no share to resume"

        /** Whether a computer that listed [features] can take a share back: older computers never ask, so theirs stop as before. */
        fun resumes(features: Set<String>): Boolean = FEATURE in features

        /**
         * Whether the resumed share comes with control: only when it had
         * control when it dropped (not after the person stopped control) and
         * control is still allowed for that computer now.
         */
        fun resumedControl(heldControl: Boolean, allowedNow: Boolean): Boolean = heldControl && allowedNow
    }
}

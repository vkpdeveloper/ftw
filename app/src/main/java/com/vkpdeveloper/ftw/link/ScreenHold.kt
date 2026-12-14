package com.vkpdeveloper.ftw.link

/**
 * When the phone's screen is held on for a computer ([PhoneControlService.keepAwake]),
 * and when it is let go so the phone can sleep as it would on its own.
 *
 * Control: held while a computer controls the phone and wants it awake, except
 * while that computer's mirror window is out of sight (`screen.set` with
 * `paused`) and once [CONTROL_IDLE_MS] pass with no input from it; the next
 * input holds it again.
 */
internal object ScreenHold {
    /** Control with no input from the computer for this long lets the screen go. */
    const val CONTROL_IDLE_MS = 90_000L

    /** For a computer in control: it [wanted] the screen on, its window shows, and it sent input lately. */
    fun forControl(wanted: Boolean, controlling: Boolean, paused: Boolean, sinceInputMs: Long): Boolean =
        wanted && controlling && !paused && sinceInputMs < CONTROL_IDLE_MS
}

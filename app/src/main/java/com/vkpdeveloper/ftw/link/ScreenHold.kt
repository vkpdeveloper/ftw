package com.vkpdeveloper.ftw.link

/**
 * When the phone's screen is held on for a computer ([PhoneControlService.keepAwake]),
 * and when it is let go so the phone can sleep as it would on its own.
 *
 * Control: held while a computer controls the phone and wants it awake, except
 * while that computer's mirror window is out of sight (`screen.set` with
 * `paused`) and once [CONTROL_IDLE_MS] pass with no input from it; the next
 * input holds it again.
 *
 * Agents: held while an agent's request is under way and for [AGENT_MS] after
 * the last one, not for as long as its session lasts ([LinkAgent.IDLE_MS]).
 */
internal object ScreenHold {
    /** Control with no input from the computer for this long lets the screen go. */
    const val CONTROL_IDLE_MS = 90_000L

    /** Agents' last request ended this long ago: the screen goes. */
    const val AGENT_MS = 45_000L

    /** For a computer in control: it [wanted] the screen on, its window shows, and it sent input lately. */
    fun forControl(wanted: Boolean, controlling: Boolean, paused: Boolean, sinceInputMs: Long): Boolean =
        wanted && controlling && !paused && sinceInputMs < CONTROL_IDLE_MS

    /** For [agents] using the phone: a request under way, or the last one ended under [AGENT_MS] ago. */
    fun forAgents(agents: Int, calls: Int, sinceCallMs: Long): Boolean =
        agents > 0 && (calls > 0 || sinceCallMs < AGENT_MS)
}

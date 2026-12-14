package com.vkpdeveloper.ftw.link

/**
 * The screen share's picture paused while nobody can see it: the computer's
 * window is out of sight (`screen.set` with `paused`, echoed in the reply),
 * or the phone's own screen is off ([screenOff], told in `screen.state` with
 * `paused`). The drain thread asks [change] each turn: on a pause it lets go
 * of the encoder, so nothing is captured, encoded or sent, and waits; on going
 * on it starts a new one, which sends parameter sets and a key frame first.
 * The phone's sound (its own capture) and control go on throughout.
 */
internal class VideoPause {
    /** The computer's window is out of sight. */
    @Volatile var wanted = false

    /** The phone's screen is off (or shows its always-on display): there is nothing to show. */
    @Volatile var screenOff = false

    /** Whether the picture should be paused now, for either reason. */
    val target: Boolean
        get() = wanted || screenOff

    /** Paused now, as the drain thread last applied it. Drain thread. */
    var paused = false
        private set

    /** True to pause now, false to go on now, null when nothing changes. Drain thread. */
    fun change(): Boolean? {
        val now = target
        if (now == paused) return null
        paused = now
        return now
    }

    /**
     * A share held after its connection dropped was taken back: a new encoder
     * runs and sends, so it is not paused now, whatever it was before. Drain thread.
     */
    fun resumed() {
        paused = false
    }

    companion object {
        /** The `screen.set` field, and its reply's echo from phones that pause. */
        const val PARAM = "paused"
    }
}

package com.vkpdeveloper.ftw.pausedapps

/**
 * Pure timing rules for paused apps. A paused app can only be used once the
 * user has asked for it and then waited out the pause. After that it stays
 * unlocked for a set window, then locks again.
 */
object PausedAppGate {
    const val DEFAULT_WAIT_MINUTES = 10
    const val MIN_WAIT_MINUTES = 1
    const val MAX_WAIT_MINUTES = 60

    const val DEFAULT_OPEN_MINUTES = 15
    const val MIN_OPEN_MINUTES = 1
    const val MAX_OPEN_MINUTES = 240

    /** State of one paused app relative to a moment in time. */
    sealed class State {
        /** No request in flight: opening it starts a pause. */
        object Locked : State()

        /** A request was made; [remainingMillis] until it can be opened. */
        data class Waiting(val remainingMillis: Long) : State()

        /** The wait is over; the app may be used until [untilMillis]. */
        data class Unlocked(val untilMillis: Long) : State()
    }

    /**
     * [waitMillis] is how long the user waits after asking; [openMillis] is how
     * long the app then stays usable before it locks again.
     */
    fun state(requestedAt: Long?, waitMillis: Long, openMillis: Long, now: Long): State {
        if (requestedAt == null) return State.Locked
        val opensAt = requestedAt + waitMillis
        if (now < opensAt) return State.Waiting(opensAt - now)
        val until = opensAt + openMillis
        return if (now < until) State.Unlocked(until) else State.Locked
    }

    fun isUnlocked(requestedAt: Long?, waitMillis: Long, openMillis: Long, now: Long): Boolean =
        state(requestedAt, waitMillis, openMillis, now) is State.Unlocked

    fun waitMillis(minutes: Int): Long =
        minutes.coerceIn(MIN_WAIT_MINUTES, MAX_WAIT_MINUTES) * 60_000L

    fun openMillis(minutes: Int): Long =
        minutes.coerceIn(MIN_OPEN_MINUTES, MAX_OPEN_MINUTES) * 60_000L

    /** Millis until an unpause asked for at [requestedAt] takes effect. */
    fun unpauseRemaining(requestedAt: Long, waitMillis: Long, now: Long): Long =
        (requestedAt + waitMillis - now).coerceAtLeast(0L)

    /**
     * A longer wait tightens the pause and applies at once. A shorter one
     * loosens it, so it waits, but only while a timer is running: with nothing
     * in flight there is no pause to undo, and deferring would just be noise.
     */
    fun waitChangeIsImmediate(current: Int, requested: Int, timerRunning: Boolean): Boolean =
        requested >= current || !timerRunning

    /** Same rule for the open time: shorter applies at once, longer waits while a timer runs. */
    fun openChangeIsImmediate(current: Int, requested: Int, timerRunning: Boolean): Boolean =
        requested <= current || !timerRunning
}

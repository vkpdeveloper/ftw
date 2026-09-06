package com.vkpdeveloper.ftw.assistant.wake

/**
 * Everything the wake word needs to be true before the microphone opens. Kept free of Android
 * types so the truth table is testable off-device.
 */
data class WakeWordConditions(
    val wakeWordEnabled: Boolean,
    val assistantEnabled: Boolean,
    val chatGptEnabled: Boolean,
    val defaultLauncher: Boolean,
    val screenOn: Boolean,
    val unlocked: Boolean,
    val microphonePermission: Boolean,
    val microphoneAvailable: Boolean,
    val modelsReady: Boolean,
    val sessionInProgress: Boolean,
)

object WakeWordEligibility {
    /** Listening runs only while every condition holds. Any one going false stops capture. */
    fun shouldListen(conditions: WakeWordConditions): Boolean =
        conditions.wakeWordEnabled &&
            conditions.assistantEnabled &&
            conditions.chatGptEnabled &&
            conditions.defaultLauncher &&
            conditions.screenOn &&
            conditions.unlocked &&
            conditions.microphonePermission &&
            conditions.microphoneAvailable &&
            conditions.modelsReady &&
            !conditions.sessionInProgress

    /**
     * The service itself only stops for reasons that will not come back on their own. A locked
     * screen or an in-progress session releases the microphone but keeps the service alive, so
     * listening can resume without a visible activity to legally start it again.
     */
    fun shouldStopService(conditions: WakeWordConditions): Boolean =
        !conditions.wakeWordEnabled ||
            !conditions.assistantEnabled ||
            !conditions.chatGptEnabled ||
            !conditions.defaultLauncher ||
            !conditions.microphonePermission
}

/**
 * Drops detections that arrive too close together, so one spoken "activate" cannot fire twice.
 * Times are elapsed milliseconds from any monotonic clock.
 */
class WakeWordCooldown(private val windowMillis: Long = COOLDOWN_MILLIS) {
    private var lastFiredAt: Long? = null

    fun accept(nowMillis: Long): Boolean {
        val last = lastFiredAt
        if (last != null && nowMillis - last < windowMillis) return false
        lastFiredAt = nowMillis
        return true
    }

    fun reset() {
        lastFiredAt = null
    }

    companion object {
        const val COOLDOWN_MILLIS = 2000L
    }
}

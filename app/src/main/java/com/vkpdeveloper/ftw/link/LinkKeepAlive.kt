package com.vkpdeveloper.ftw.link

import android.content.Context
import android.os.PowerManager
import org.json.JSONObject

/**
 * How long a quiet computer stays connected, and what the phone says when it
 * answers a ping.
 *
 * Computers ping and the phone only answers, so the phone drops a connection
 * that went quiet for longer than its computer pings. Older computers ping
 * every 10 s (20 s before), so for them a minute of silence means gone. A
 * computer that lists [FEATURE] in its hello, to a phone that lists it too,
 * pings an idle link only every 60 s, or every 120 s while the phone's last
 * pong said its screen is off, so its connection is kept for [SLOW_LIMIT_MS].
 */
internal object LinkKeepAlive {
    /** `hello.features` of both sides: idle links are pinged rarely. */
    const val FEATURE = "slowPing"
    /** Field of the pong to a computer that lists [FEATURE]: the phone's screen is off. */
    const val SCREEN_OFF = "screenOff"
    /** For computers that ping every 10 or 20 s. */
    const val LIMIT_MS = 60_000L
    /** For computers that list [FEATURE]: twice their longest idle ping, 120 s. */
    const val SLOW_LIMIT_MS = 240_000L

    fun limitMs(remoteFeatures: Set<String>): Long = if (FEATURE in remoteFeatures) SLOW_LIMIT_MS else LIMIT_MS

    fun isSilent(lastReceivedAt: Long, now: Long, remoteFeatures: Set<String>): Boolean = now - lastReceivedAt > limitMs(remoteFeatures)

    /** The answer to a ping: with the screen's state for a computer that lists [FEATURE]. */
    fun pong(context: Context, remoteFeatures: Set<String>): JSONObject = pong(remoteFeatures) { screenOff(context) }

    fun pong(remoteFeatures: Set<String>, screenOff: () -> Boolean): JSONObject {
        val pong = JSONObject().put("t", "pong")
        if (FEATURE in remoteFeatures) pong.put(SCREEN_OFF, screenOff())
        return pong
    }

    private fun screenOff(context: Context): Boolean =
        runCatching { context.getSystemService(PowerManager::class.java)?.isInteractive == false }.getOrDefault(false)
}

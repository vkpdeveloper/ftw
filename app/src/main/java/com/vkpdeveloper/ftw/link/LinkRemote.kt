package com.vkpdeveloper.ftw.link

import org.json.JSONObject

/**
 * The phone as a remote for a computer (docs/companion-protocol-remote.md):
 * media keys, volume, lock and slides, sent to a computer whose hello lists
 * [FEATURE]. The screen is [RemoteActivity].
 */
object LinkRemote {
    const val FEATURE = "remote"

    const val PLAY_PAUSE = "play_pause"
    const val NEXT = "next"
    const val PREV = "prev"
    const val VOLUME_UP = "volume_up"
    const val VOLUME_DOWN = "volume_down"
    const val MUTE = "mute"
    const val VOLUME_SET = "volume_set"
    const val LOCK = "lock"
    const val SLIDE_NEXT = "slide_next"
    const val SLIDE_PREV = "slide_prev"
    const val SLIDES_START = "slides_start"
    const val SLIDES_END = "slides_end"

    data class Computer(val fingerprint: String, val name: String, val platform: String) {
        /** "Mac", "Windows" or "Linux". */
        val platformLabel: String
            get() = when (platform) {
                "macos" -> "Mac"
                "windows" -> "Windows"
                "linux" -> "Linux"
                else -> platform
            }
    }

    /** What a computer can do right now, and its volume where it can read it. */
    data class Info(val actions: Set<String>, val volume: Int?, val muted: Boolean?)

    /** Connected computers that let this phone control them. */
    fun computers(): List<Computer> = Link.readyConnections
        .filter { FEATURE in it.remoteFeatures }
        .map { Computer(it.fingerprint, it.peerName.ifBlank { "Computer" }, it.platform) }
        .distinctBy { it.fingerprint }

    suspend fun state(fingerprint: String): Info {
        val reply = LinkRequests.send(connection(fingerprint), "remote.state")
        val list = reply.optJSONArray("actions")
        val actions = (0 until (list?.length() ?: 0)).mapNotNull { list?.optString(it)?.takeIf { s -> s.isNotBlank() } }.toSet()
        return Info(actions, volumeOf(reply), mutedOf(reply))
    }

    /** Runs [action]; the result carries no actions, only the volume where the computer read it. */
    suspend fun control(fingerprint: String, action: String, level: Int? = null): Info {
        val fields = JSONObject().put("action", action)
        if (level != null) fields.put("level", level.coerceIn(0, 100))
        val reply = LinkRequests.send(connection(fingerprint), "remote.control", fields)
        return Info(emptySet(), volumeOf(reply), mutedOf(reply))
    }

    private fun connection(fingerprint: String): LinkConnection =
        Link.readyConnections.firstOrNull { it.fingerprint == fingerprint && FEATURE in it.remoteFeatures }
            ?: throw LinkError.failed("Not connected")

    private fun volumeOf(reply: JSONObject): Int? =
        if (reply.has("volume") && !reply.isNull("volume")) reply.optInt("volume").coerceIn(0, 100) else null

    private fun mutedOf(reply: JSONObject): Boolean? =
        if (reply.has("muted") && !reply.isNull("muted")) reply.optBoolean("muted") else null
}

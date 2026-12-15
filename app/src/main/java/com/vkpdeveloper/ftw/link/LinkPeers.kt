package com.vkpdeveloper.ftw.link

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** "Mac", "Windows" or "Linux" for a computer's platform as it says it. */
internal fun platformLabel(platform: String): String = when (platform) {
    "macos" -> "Mac"
    "windows" -> "Windows"
    "linux" -> "Linux"
    else -> platform
}

/** A computer this phone paired with. */
data class LinkPeer(
    val fingerprint: String,
    val publicKey: String,
    val name: String,
    val platform: String,
    val pairedAt: Long,
    val lastSeen: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("fingerprint", fingerprint)
        .put("publicKey", publicKey)
        .put("name", name)
        .put("platform", platform)
        .put("pairedAt", pairedAt)
        .put("lastSeen", lastSeen)

    /** "Mac", "Windows" or "Linux". */
    val platformLabel: String get() = platformLabel(platform)

    companion object {
        fun fromJson(json: JSONObject) = LinkPeer(
            fingerprint = json.getString("fingerprint"),
            publicKey = json.getString("publicKey"),
            name = json.optString("name"),
            platform = json.optString("platform"),
            pairedAt = json.optLong("pairedAt"),
            lastSeen = json.optLong("lastSeen"),
        )
    }
}

/**
 * Paired computers. App state, not config: a peer's key only means
 * something to this phone's key, so it lives in its own prefs file that no
 * backup copies, next to the key in [LinkKeys].
 */
object LinkPeers {
    private const val FILE = "link_peers"
    private const val KEY = "peers"

    private val mutable = MutableStateFlow<List<LinkPeer>>(emptyList())
    val peers: StateFlow<List<LinkPeer>> = mutable
    @Volatile private var loaded = false

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val text = file(context).getString(KEY, null)
            mutable.value = runCatching {
                val array = JSONArray(text ?: "[]")
                List(array.length()) { LinkPeer.fromJson(array.getJSONObject(it)) }
            }.getOrDefault(emptyList())
            loaded = true
        }
    }

    fun find(context: Context, publicKey: ByteArray): LinkPeer? {
        ensureLoaded(context)
        val hex = LinkWire.hex(publicKey)
        return mutable.value.firstOrNull { it.publicKey == hex }
    }

    fun add(context: Context, publicKey: ByteArray, name: String, platform: String) {
        ensureLoaded(context)
        val now = System.currentTimeMillis()
        val peer = LinkPeer(LinkWire.fingerprint(publicKey), LinkWire.hex(publicKey), name, platform, now, now)
        save(context, mutable.value.filterNot { it.publicKey == peer.publicKey } + peer)
    }

    fun touch(context: Context, fingerprint: String, name: String) {
        ensureLoaded(context)
        save(context, mutable.value.map {
            if (it.fingerprint == fingerprint) it.copy(lastSeen = System.currentTimeMillis(), name = name.ifBlank { it.name }) else it
        })
    }

    fun remove(context: Context, fingerprint: String) {
        ensureLoaded(context)
        save(context, mutable.value.filterNot { it.fingerprint == fingerprint })
        LinkPermissions.forget(context, fingerprint)
    }

    fun clear(context: Context) {
        save(context, emptyList())
        LinkPermissions.clear(context)
        loaded = true
    }

    private fun save(context: Context, list: List<LinkPeer>) {
        mutable.value = list
        file(context).edit { putString(KEY, JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()) }
    }

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}

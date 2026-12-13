package com.vkpdeveloper.ftw.link

import org.json.JSONObject
import java.security.MessageDigest

/**
 * A list asked again (docs/companion-protocol.md, "Lean replies"). To a
 * computer whose hello lists [FEATURE], a list's reply carries the `hash` of
 * its data, and one the computer already holds (its `have`) goes back as
 * `same: true` with no data.
 */
object LinkSame {
    const val FEATURE = "same"

    /** contacts.list has its own `rev`. */
    val REQUESTS = setOf(
        "notif.list", "sms.threads", "sms.messages", "contacts.search", "calllog.list",
        "photos.recent", "files.list", "apps.list", "sync.list", "screentime.days", "chats.list",
    )

    /** The first 16 hex digits of SHA-256 of [data] as JSON, before t and re are added. */
    fun hash(data: JSONObject): String =
        LinkWire.hex(MessageDigest.getInstance("SHA-256").digest(data.toString().toByteArray(Charsets.UTF_8)).copyOf(8))

    /** What to send for [request] of [type] with [data]: [data] as it is unless the computer listed [FEATURE]. */
    fun reply(remoteFeatures: Set<String>, type: String, request: JSONObject, data: JSONObject): JSONObject {
        if (FEATURE !in remoteFeatures || type !in REQUESTS || data.has("stream")) return data
        val hash = hash(data)
        if (request.optString("have") == hash) return JSONObject().put("same", true)
        return data.put("hash", hash)
    }
}

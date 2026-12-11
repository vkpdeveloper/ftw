package com.vkpdeveloper.ftw.link

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Requests the phone sends to a computer, such as the remote's. The
 * computer answers with `ok` or `err` carrying `re`, which [LinkHandlers]
 * hands to [onReply]. Ids count on their own, apart from the computer's.
 */
object LinkRequests {
    private const val TIMEOUT_MS = 5_000L

    private class Pending(val connection: LinkConnection, val result: CompletableDeferred<JSONObject>)

    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, Pending>()

    /** The reply's fields. Throws [LinkError] for an `err`, a closed connection or no answer in time. */
    suspend fun send(connection: LinkConnection, type: String, fields: JSONObject = JSONObject(), timeoutMs: Long = TIMEOUT_MS): JSONObject {
        if (!connection.ready || connection.closed) throw LinkError.failed("Not connected")
        val id = nextId.getAndIncrement()
        val result = CompletableDeferred<JSONObject>()
        pending[id] = Pending(connection, result)
        try {
            connection.send(JSONObject(fields.toString()).put("t", type).put("id", id))
            return withTimeout(timeoutMs) { result.await() }
        } catch (e: TimeoutCancellationException) {
            throw LinkError.failed(if (connection.closed) "Not connected" else "The computer did not answer")
        } finally {
            pending.remove(id)
        }
    }

    /** An `ok` or `err` from a computer. */
    fun onReply(connection: LinkConnection, message: JSONObject) {
        val entry = pending[message.optInt("re", -1)] ?: return
        if (entry.connection !== connection) return
        if (message.optString("t") == "ok") {
            entry.result.complete(message)
        } else {
            val code = message.optString("code").ifBlank { "failed" }
            entry.result.completeExceptionally(LinkError(code, message.optString("msg").ifBlank { "The computer could not do that" }))
        }
    }
}

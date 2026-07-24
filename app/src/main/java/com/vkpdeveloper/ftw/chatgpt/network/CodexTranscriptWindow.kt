package com.vkpdeveloper.ftw.chatgpt.network

import org.json.JSONObject

/**
 * Chooses which slice of the transcript is sent to the Responses API.
 *
 * The prompt cache only pays off when the *head* of the request is byte-stable
 * across turns. A plain `takeLast(n)` window slides by one item every turn once
 * the transcript passes `n`, so the first cached token differs on every request
 * and the whole prefix is re-billed as fresh input.
 *
 * So the start of the window is sticky: it only moves when the live window grows
 * past [HIGH_WATER_ITEMS], and then it jumps far enough to leave about
 * [KEEP_ITEMS]. Between those jumps the prefix is identical and cacheable; each
 * jump costs one cold prefix and buys roughly 30 more items of stability.
 *
 * The new start is always a user message, so a `function_call_output` is never
 * sent without the `function_call` it answers (the API rejects that).
 */
object CodexTranscriptWindow {
    /** Re-trim once the live window exceeds this many items. */
    const val HIGH_WATER_ITEMS = 100

    /** Target size right after a trim; the gap to the high-water is the hysteresis. */
    const val KEEP_ITEMS = 70

    /**
     * The window start for this turn, given the sticky [currentStart] from the
     * previous turn. Monotonic: it never moves backwards, so a cached prefix is
     * never invalidated by a shorter transcript.
     */
    fun nextStart(transcript: List<CodexInputItem>, currentStart: Int): Int {
        val start = currentStart.coerceIn(0, transcript.size)
        if (transcript.size - start <= HIGH_WATER_ITEMS) return start
        val desired = transcript.size - KEEP_ITEMS
        // First user message at or after the desired cut. Falling back to the
        // last user message keeps the window whole even when a single turn is
        // huge; if there is no user message at all, hold the current start.
        return userBoundaryAtOrAfter(transcript, desired)
            ?: lastUserBoundary(transcript, start)
            ?: start
    }

    /**
     * A detached copy — never a `subList` view, because the caller keeps
     * appending to the transcript while the request is in flight.
     */
    fun apply(transcript: List<CodexInputItem>, start: Int): List<CodexInputItem> =
        transcript.drop(start.coerceIn(0, transcript.size))

    private fun userBoundaryAtOrAfter(transcript: List<CodexInputItem>, from: Int): Int? {
        for (index in from.coerceAtLeast(0) until transcript.size) {
            if (transcript[index].isUserMessage()) return index
        }
        return null
    }

    private fun lastUserBoundary(transcript: List<CodexInputItem>, after: Int): Int? {
        for (index in transcript.lastIndex downTo after.coerceAtLeast(0)) {
            if (transcript[index].isUserMessage()) return index
        }
        return null
    }
}

/**
 * Whether this item is a user turn. Items restored from history arrive as
 * [CodexInputItem.Raw], so the role is read out of the JSON rather than the
 * Kotlin type.
 */
internal fun CodexInputItem.isUserMessage(): Boolean = when (this) {
    is CodexInputItem.Message -> role == "user"
    is CodexInputItem.ToolResult -> false
    is CodexInputItem.Raw -> runCatching {
        val obj = JSONObject(json)
        obj.optString("type", "message") == "message" && obj.optString("role") == "user"
    }.getOrDefault(false)
}

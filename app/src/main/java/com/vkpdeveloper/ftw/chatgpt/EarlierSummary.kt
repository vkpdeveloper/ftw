package com.vkpdeveloper.ftw.chatgpt

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import org.json.JSONObject

/**
 * "Earlier in this chat" (C41): when the send window cuts old turns, a few
 * lines about them are pinned at the head of the window so early facts are
 * not lost. It changes only on the next cut, so the cached prefix stays.
 */
internal object EarlierSummary {
    const val MAX_LINES = 5
    private const val MAX_LINE_CHARS = 200
    private const val MAX_INPUT_CHARS = 12_000

    const val INSTRUCTIONS = "Summarise the earlier part of a chat in at most $MAX_LINES short lines. " +
        "Keep facts, numbers, names, decisions and open questions the person may come back to. " +
        "Plain text, one point per line, no heading or preamble."

    /** What the summariser reads: the previous summary, then the turns that just dropped out. */
    fun input(dropped: List<CodexInputItem>, previous: String?): String {
        val turns = dropped.mapNotNull(::line).joinToString("\n").takeLast(MAX_INPUT_CHARS)
        return listOfNotNull(previous?.let { "Summary so far:\n$it" }, "Turns:\n$turns").joinToString("\n\n")
    }

    /** At most [MAX_LINES] trimmed lines, or null when the model gave nothing usable. */
    fun normalize(output: String): String? = output.lines()
        .map { it.trim().removePrefix("- ").removePrefix("• ").trim().take(MAX_LINE_CHARS) }
        .filter(String::isNotEmpty)
        .take(MAX_LINES)
        .takeIf { it.isNotEmpty() }
        ?.joinToString("\n") { "- $it" }

    fun message(summary: String): CodexInputItem =
        CodexInputItem.Message("developer", "Earlier in this chat (no longer shown):\n$summary")

    /** "User: ..." or "Assistant: ..." for a message; tool calls and outputs are skipped. */
    private fun line(item: CodexInputItem): String? {
        val (role, text) = when (item) {
            is CodexInputItem.Message -> item.role to item.text
            is CodexInputItem.ToolResult -> return null
            is CodexInputItem.Raw -> {
                val json = runCatching { JSONObject(item.json) }.getOrNull() ?: return null
                if (json.optString("type", "message") != "message") return null
                val content = json.optJSONArray("content") ?: return null
                json.optString("role") to (0 until content.length())
                    .mapNotNull { content.optJSONObject(it)?.optString("text")?.takeIf(String::isNotBlank) }
                    .joinToString(" ")
            }
        }
        if (text.isBlank()) return null
        return when (role) {
            "user" -> "User: $text"
            "assistant" -> "Assistant: $text"
            else -> null
        }
    }
}

package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import org.json.JSONArray
import org.json.JSONObject

/**
 * Hide numbers and codes from AI (N15). One instance per request: swaps
 * phone numbers, emails, UPI ids, cards, account numbers, IFSC codes and
 * one-time codes for placeholders like `[ACCOUNT_3f2a]` before sending, and
 * puts the real values back in the streamed answer and in tool-call arguments.
 *
 * The suffix comes from the value itself, so a value gets the same placeholder
 * in every request of a chat: the model's earlier turns, which are re-sent as
 * written, keep pointing at the right thing.
 */
class AiRedactor {
    private val byValue = LinkedHashMap<String, String>()
    private val byToken = HashMap<String, String>()

    /** How many distinct values were hidden. */
    val count: Int get() = byValue.size

    fun redact(text: String): String {
        var out = text
        for ((kind, pattern) in PATTERNS) {
            out = pattern.replace(out) { match ->
                // Group 1, when a pattern has one, is the value inside its context words.
                val value = match.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: match.value
                val token = byValue.getOrPut(value) { "[${kind}_${suffix(value)}]".also { byToken[it] = value } }
                match.value.replace(value, token)
            }
        }
        return out
    }

    fun restore(text: String): String {
        if (byToken.isEmpty() || '[' !in text) return text
        return TOKEN.replace(text) { byToken[it.value] ?: it.value }
    }

    fun redact(request: CodexResponseRequest): CodexResponseRequest = request.copy(
        instructions = redact(request.instructions),
        input = request.input.map { item ->
            when (item) {
                is CodexInputItem.Message -> item.copy(text = redact(item.text))
                is CodexInputItem.ToolResult -> item.copy(output = redact(item.output))
                is CodexInputItem.Raw -> runCatching { CodexInputItem.Raw(redactJson(JSONObject(item.json)).toString()) }.getOrDefault(item)
            }
        },
    )

    /** Restores placeholders in streamed text, holding back a token split across two pieces. */
    fun restorer() = Restorer()

    inner class Restorer {
        private val pending = StringBuilder()

        fun push(text: String): List<String> {
            pending.append(text)
            val open = pending.lastIndexOf("[")
            val holdFrom = if (open >= 0 && pending.indexOf("]", open) < 0 && pending.length - open <= MAX_TOKEN) open else pending.length
            val ready = pending.substring(0, holdFrom)
            pending.delete(0, holdFrom)
            return listOf(restore(ready))
        }

        fun flush(): List<String> = listOf(restore(pending.toString())).also { pending.clear() }
    }

    // Only free text: reasoning carries encrypted content that must stay byte-for-byte.
    private fun redactJson(json: JSONObject): JSONObject {
        json.keys().asSequence().toList().forEach { key ->
            when (val value = json.opt(key)) {
                is String -> if (key in TEXT_KEYS) json.put(key, redact(value))
                is JSONObject -> json.put(key, redactJson(value))
                is JSONArray -> for (i in 0 until value.length()) {
                    value.optJSONObject(i)?.let { value.put(i, redactJson(it)) }
                }
            }
        }
        return json
    }

    companion object {
        private const val MAX_TOKEN = 16
        private val TEXT_KEYS = setOf("text", "arguments", "output")
        private val TOKEN = Regex("\\[[A-Z]+_[0-9a-f]{4}]")

        private fun suffix(value: String): String =
            java.security.MessageDigest.getInstance("SHA-1").digest(value.toByteArray())
                .take(2).joinToString("") { "%02x".format(it) }

        /** Order matters: emails before UPI ids, cards before accounts, phones before bare digit runs. */
        private val PATTERNS: List<Pair<String, Regex>> = listOf(
            "EMAIL" to Regex("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b"),
            "UPI" to Regex("\\b[A-Za-z0-9._-]{2,}@[A-Za-z]{2,}\\b"),
            "IFSC" to Regex("\\b[A-Z]{4}0[A-Z0-9]{6}\\b"),
            "CARD" to Regex("\\b(?:\\d{4}[ -]){3}\\d{4}\\b|\\b\\d{16}\\b"),
            "OTP" to Regex("(?i)(?:otp|code|pin|passcode|verification)\\D{0,20}?\\b(\\d{4,8})\\b"),
            "PHONE" to Regex("(?<![\\w+])(?:\\+\\d{1,3}[ -]?)?[6-9]\\d{4}[ -]?\\d{5}\\b"),
            // Bare long digit runs are left alone: tool output is full of timestamps and ids.
            "ACCOUNT" to Regex("\\b[Xx*]{2,}\\d{3,6}\\b|(?i)\\b(?:a/c|acct|account)\\s*(?:no\\.?\\s*)?(\\d{6,18})\\b"),
        )
    }
}

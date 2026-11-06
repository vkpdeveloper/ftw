package com.vkpdeveloper.ftw.chatgpt.memory

import org.json.JSONObject

/**
 * A fact the model offered to remember (N67, C22). Nothing is written until
 * the user says yes; the yes goes through remember_memory, so it gets the
 * same receipt and Undo as an explicit "remember this".
 */
data class MemorySuggestion(val key: String, val question: String, val answer: String) {
    fun rememberArguments(): String =
        JSONObject().put("key", key).put("question", question).put("answer", answer).toString()

    companion object {
        /** From a suggest_memory output, or null when there is nothing to offer. */
        fun from(output: String): MemorySuggestion? {
            val result = runCatching { JSONObject(output) }.getOrNull() ?: return null
            if (!result.optBoolean("ok")) return null
            val data = result.optJSONObject("data") ?: return null
            if (!data.optBoolean("suggested")) return null
            return MemorySuggestion(data.optString("key"), data.optString("question"), data.optString("answer"))
        }
    }
}

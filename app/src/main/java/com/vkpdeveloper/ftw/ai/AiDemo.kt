package com.vkpdeveloper.ftw.ai

import org.json.JSONArray
import org.json.JSONObject

/**
 * Debug demo chat lines for the foundations tools, so receipts, Undo and
 * settings changes can be checked without signing in (see DemoChatStream).
 */
object AiDemo {
    const val CALL_PREFIX = "demo-ai-"

    fun callFor(text: String): Pair<String, JSONObject>? {
        val lower = text.lowercase()
        return when {
            "light theme" in lower -> "propose_config_change" to changes("appearance.theme" to "\"light\"")
            "dark theme" in lower -> "propose_config_change" to changes("appearance.theme" to "\"dark\"")
            "unlock" in lower || "app lock" in lower -> "propose_config_change" to changes("appLock.enabled" to "false")
            "milk" in lower -> "add_tasks" to JSONObject()
                .put("tasks", JSONArray().put("Buy milk").put("Call the bank"))
                .put("date", JSONObject.NULL)
            else -> null
        }
    }

    fun reply(output: String): String {
        val json = runCatching { JSONObject(output) }.getOrNull() ?: return "Done."
        if (!json.optBoolean("ok")) return json.optJSONObject("error")?.optString("message").orEmpty().ifBlank { "Couldn't do that." }
        return json.optJSONObject("receipt")?.optString("text")?.ifBlank { null } ?: "Done."
    }

    private fun changes(vararg pairs: Pair<String, String>) = JSONObject().put(
        "changes",
        JSONArray(pairs.map { (path, value) -> JSONObject().put("path", path).put("value", value) }),
    )
}

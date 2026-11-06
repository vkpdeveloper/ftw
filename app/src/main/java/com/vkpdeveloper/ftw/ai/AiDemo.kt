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
            "am i free" in lower || "free time" in lower -> "find_free_time" to JSONObject()
                .put("duration_minutes", 60).put("from", today(0)).put("to", today(1))
            "my calendar" in lower -> "list_events" to JSONObject().put("from", today(0)).put("to", today(6))
            "add meeting" in lower -> "create_event" to JSONObject()
                .put("title", "Coffee with Ana").put("start", today(1) + "T16:00").put("end", JSONObject.NULL)
                .put("all_day", false).put("location", "Blue Tokai")
            "milk" in lower -> "add_tasks" to JSONObject()
                .put("tasks", JSONArray().put("Buy milk").put("Call the bank"))
                .put("date", JSONObject.NULL)
            else -> null
        }
    }

    fun reply(output: String): String {
        val json = runCatching { JSONObject(output) }.getOrNull() ?: return "Done."
        if (!json.optBoolean("ok")) return json.optJSONObject("error")?.optString("message").orEmpty().ifBlank { "Couldn't do that." }
        json.optJSONObject("receipt")?.optString("text")?.ifBlank { null }?.let { return it }
        val data = json.optJSONObject("data") ?: return "Done."
        data.optJSONArray("events")?.let { events ->
            if (events.length() == 0) return "Nothing on your calendar then."
            return List(events.length()) { events.getJSONObject(it) }
                .joinToString("\n") { "${it.optString("start").replace('T', ' ')}  ${it.optString("title")}" }
        }
        data.optJSONArray("free")?.let { free ->
            if (free.length() == 0) return "No free hour then."
            return "Free:\n" + List(free.length()) { free.getJSONObject(it) }
                .joinToString("\n") { "${it.optString("start").replace('T', ' ')} to ${it.optString("end").substringAfter('T')}" }
        }
        return "Done."
    }

    private fun today(plusDays: Int): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        .format(System.currentTimeMillis() + plusDays * 86_400_000L)

    private fun changes(vararg pairs: Pair<String, String>) = JSONObject().put(
        "changes",
        JSONArray(pairs.map { (path, value) -> JSONObject().put("path", path).put("value", value) }),
    )
}

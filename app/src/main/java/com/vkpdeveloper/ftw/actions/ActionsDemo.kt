package com.vkpdeveloper.ftw.actions

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.notifications.digest.NotificationActions
import com.vkpdeveloper.ftw.notifications.digest.NotificationDigest
import com.vkpdeveloper.ftw.notifications.digest.NotificationReply
import org.json.JSONObject

/**
 * Debug demo stream only: the tool calls a model would make for the action
 * requests, so chat and the assistant can be checked on an emulator with no
 * sign-in. The tools themselves run for real.
 */
object ActionsDemo {
    const val CALL_PREFIX = "demo-act-"

    /** One call, or one per "and"-joined part when each part is an action (N63's plan). */
    fun callsFor(userText: String): List<Pair<String, JSONObject>> {
        val parts = userText.split(Regex(",? and |, ")).map { it.trim() }.filter { it.isNotEmpty() }
        val several = parts.mapNotNull(::callFor)
        if (parts.size > 1 && several.size == parts.size) return several
        return listOfNotNull(callFor(userText))
    }

    fun callFor(userText: String): Pair<String, JSONObject>? {
        val text = userText.lowercase()
        fun after(vararg words: String) = words.firstNotNullOfOrNull { w ->
            text.indexOf(w).takeIf { it >= 0 }?.let { userText.substring(it + w.length).trim().trimEnd('.', '?', '!') }
        }
        val messageTo = Regex("\\b(?:tell|text|message) (\\p{L}+)").find(text)?.groupValues?.get(1)
        return when {
            text.startsWith("remind me") -> ReminderTools.SET_REMINDER to JSONObject()
                .put("text", "Buy milk")
                .put("at", if ("leave" in text || "home" in text) JSONObject.NULL else java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm", java.util.Locale.US).format(System.currentTimeMillis() + 2 * 60_000))
                .put("place", if ("leave" in text) "work" else if ("home" in text) "home" else JSONObject.NULL)
                .put("leaving", "leave" in text)
            text.startsWith("what did ") -> NotificationTools.SEARCH_NOTIFICATIONS to JSONObject()
                .put("query", Regex("what did (\\p{L}+)").find(text)?.groupValues?.get(1))
                .put("app", JSONObject.NULL).put("hours", JSONObject.NULL)
            messageTo != null -> ActionTools.DRAFT_MESSAGE to JSONObject()
                .put("contact", messageTo)
                .put("text", "Running 10 minutes late, sorry!")
                .put("channel", if ("sms" in text) "sms" else JSONObject.NULL)
            "cab to" in text || "ride to" in text -> ActionTools.BOOK_RIDE to JSONObject()
                .put("drop", after("cab to ", "ride to ")).put("app", JSONObject.NULL)
            "navigate to" in text || "directions to" in text -> ActionTools.NAVIGATE to JSONObject()
                .put("destination", after("navigate to ", "directions to ")).put("mode", JSONObject.NULL)
            text.startsWith("play ") -> ActionTools.PLAY_MEDIA to JSONObject()
                .put("query", userText.substring(5).trim()).put("app", JSONObject.NULL)
            "what shortcuts" in text -> ActionTools.LIST_APP_SHORTCUTS to JSONObject()
                .put("query", JSONObject.NULL).put("app", JSONObject.NULL).put("limit", 10)
            "shortcut " in text -> ActionTools.OPEN_SHORTCUT to JSONObject()
                .put("query", after("shortcut ")).put("app", JSONObject.NULL)
            text.startsWith("look into ") -> Errands.START_ERRAND to JSONObject().put("prompt", userText.substring(10).trim())
            text.startsWith("every ") -> ScheduledAsks.SCHEDULE_ASK to JSONObject()
                .put("prompt", "How did my spending go this week?").put("days", org.json.JSONArray().put(7))
                .put("time", "20:00").put("month_day", JSONObject.NULL)
            "pay " in text && "@" in text -> ActionTools.PAY_UPI to JSONObject()
                .put("upi_id", text.split(' ').first { "@" in it })
                .put("payee", JSONObject.NULL).put("amount", 250).put("note", "dinner")
            else -> null
        }
    }

    /** One-shot answers for the notification digest and reply drafts. */
    fun quick(request: CodexResponseRequest): String? {
        val user = request.input.filterIsInstance<CodexInputItem.Message>().lastOrNull()?.text.orEmpty()
        return when (request.promptCacheKey) {
            NotificationDigest.CACHE_KEY -> user.lines().take(3).mapNotNull { row ->
                val parts = row.substringAfter(". ").split(" | ")
                val n = row.substringBefore('.').toIntOrNull() ?: return@mapNotNull null
                val who = parts.getOrNull(1).orEmpty()
                val words = parts.getOrNull(2).orEmpty().split(' ').take(5).joinToString(" ")
                "$n|" + if ('?' in row) "$who asked: $words" else "$who: $words"
            }.joinToString("\n").ifEmpty { "none" }
            NotificationReply.CACHE_KEY -> "Yes, 7 works\n7:30 is better for me\nCan I confirm tonight?"
            NotificationActions.CACHE_KEY ->
                if ("Catch the user up" in request.instructions) "Sunday lunch is at 1 pm at Meena aunty's.\nAmma asked everyone to bring a dessert.\nNothing for you to do."
                else "Send the deck to Arun | thursday"
            ScheduledAsks.CACHE_KEY ->
                "You spent ₹14,300 this week, about ₹1,900 more than usual.\nMost of the extra was food delivery: ₹3,200 across 5 orders.\nGroceries and travel were normal."
            Errands.CACHE_KEY ->
                "The Pixel 9a is the better buy for you at ₹49,999.\nIt gets 7 years of updates against 4 on the Galaxy A56.\nBattery and cameras are close; the A56 charges faster.\nBoth are in stock at Croma this week."
            com.vkpdeveloper.ftw.profiles.PlainRules.CACHE_KEY ->
                "{\"profile\":\"Drive\",\"when\":{\"type\":\"headphones\"},\"dnd\":true,\"ringer\":null,\"skipped\":[\"text Riya\"]}"
            else -> null
        }
    }

    /** What the model would say after the tool ran. */
    fun reply(output: String): String {
        val json = runCatching { JSONObject(output) }.getOrNull() ?: return "Done."
        if (!json.optBoolean("ok")) return json.optJSONObject("error")?.optString("message").orEmpty().ifBlank { "That didn't work." }
        val data = json.optJSONObject("data") ?: return "Done."
        data.optJSONArray("notifications")?.let { rows ->
            if (rows.length() == 0) return "Nothing kept matches that."
            return (0 until rows.length()).joinToString("\n") {
                val row = rows.getJSONObject(it)
                "- ${row.optString("from")} (${row.optString("app")}, ${row.optString("when")}): ${row.optString("text")}"
            }
        }
        data.optJSONArray("shortcuts")?.let { rows ->
            if (rows.length() == 0) return "No app here offers shortcuts right now."
            return (0 until rows.length()).joinToString("\n") {
                val row = rows.getJSONObject(it)
                "- ${row.optString("app")}: ${row.optString("label")}"
            }
        }
        return data.optString("message").ifBlank { "Done." }
    }
}

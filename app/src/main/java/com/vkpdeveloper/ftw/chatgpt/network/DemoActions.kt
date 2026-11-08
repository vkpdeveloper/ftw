package com.vkpdeveloper.ftw.chatgpt.network

import java.util.Calendar
import java.util.Locale
import org.json.JSONObject

/**
 * Debug demo only: the tool call a model would make for the action requests
 * the assistant and Chats handle (screen pulls, messages, open-in-app jobs,
 * app shortcuts). Plain phrase rules, so the real tools run without signing in.
 */
internal object DemoActions {
    /** What the demo says once the tool has run: its message, question or error. */
    fun answer(output: String): String {
        val result = runCatching { JSONObject(output) }.getOrNull() ?: return "Done."
        result.optJSONObject("error")?.let { return it.optString("message", "That didn't work.") }
        val data = result.optJSONObject("data") ?: result
        data.optJSONArray("shortcuts")?.let { list ->
            if (list.length() == 0) return "No app shortcuts here."
            return "Shortcuts: " + (0 until list.length()).joinToString(", ") {
                list.getJSONObject(it).let { s -> "${s.optString("label")} in ${s.optString("app")}" }
            } + "."
        }
        if (data.optBoolean("needs_choice")) {
            val options = data.optJSONArray("options")
            return data.optString("question") + " " + (0 until (options?.length() ?: 0)).joinToString(" or ") { options!!.getString(it) } + "?"
        }
        return data.optString("message", "Done.")
    }

    /** [spoken] is the request alone; [screen] the screen text it came with, if any. */
    fun call(spoken: String, screen: String?): Pair<String, JSONObject>? {
        val ask = spoken.trim().lowercase(Locale.ROOT).removeSuffix(".")
        if (screen != null) pull(ask, screen)?.let { return "save_from_screen" to it }
        val (rest, app) = splitApp(ask)
        return when {
            MESSAGE.find(rest) != null -> {
                val match = MESSAGE.find(rest)!!
                val via = app ?: when (match.groupValues[1]) {
                    "text" -> "SMS"
                    "whatsapp" -> "WhatsApp"
                    else -> null
                }
                "message_contact" to JSONObject()
                    .put("contact", match.groupValues[2].replaceFirstChar(Char::uppercase))
                    .put("text", match.groupValues[3].replaceFirstChar(Char::uppercase))
                    .put("app", via ?: JSONObject.NULL)
            }
            rest.startsWith("pay ") -> {
                val upi = UPI.find(rest)?.value ?: return null
                "pay_upi" to JSONObject()
                    .put("upi_id", upi)
                    .put("payee", upi.substringBefore('@').replaceFirstChar(Char::uppercase))
                    .put("amount", NUMBER.find(rest.replace(upi, ""))?.value?.toDouble() ?: JSONObject.NULL)
                    .put("note", JSONObject.NULL)
                    .put("app", app ?: JSONObject.NULL)
            }
            rest.startsWith("directions to ") || rest.startsWith("navigate to ") ->
                "navigate" to JSONObject()
                    .put("destination", rest.substringAfter(" to "))
                    .put("mode", JSONObject.NULL)
                    .put("app", app ?: JSONObject.NULL)
            rest.startsWith("book a ride to ") ->
                "book_ride" to JSONObject().put("drop", rest.substringAfter(" to ")).put("app", app ?: JSONObject.NULL)
            rest.startsWith("play ") && rest.length > 5 ->
                "play_media" to JSONObject().put("query", rest.removePrefix("play ")).put("app", app ?: JSONObject.NULL)
            rest.startsWith("email ") ->
                "compose_email" to JSONObject()
                    .put("to", EMAIL.find(rest)?.value ?: JSONObject.NULL)
                    .put("subject", rest.substringAfter(" about ", "").ifBlank { null } ?: JSONObject.NULL)
                    .put("body", JSONObject.NULL)
                    .put("app", app ?: JSONObject.NULL)
            rest.startsWith("share ") ->
                "share_text" to JSONObject().put("text", rest.removePrefix("share ")).put("app", app ?: JSONObject.NULL)
            rest.startsWith("what shortcuts") ->
                "find_app_shortcuts" to JSONObject().put("query", JSONObject.NULL).put("app", app ?: JSONObject.NULL)
            rest.startsWith("shortcut ") ->
                "run_app_shortcut" to JSONObject().put("query", rest.removePrefix("shortcut ")).put("app", app ?: JSONObject.NULL)
            else -> null
        }
    }

    /** "add this as a task", "log this spend", "put this on my calendar"; "maybe" makes it unsure. */
    private fun pull(ask: String, screen: String): JSONObject? {
        val kind = when {
            "as a task" in ask -> "task"
            "this spend" in ask -> "spend"
            "calendar" in ask -> "event"
            else -> return null
        }
        val lines = screen.lines().map(String::trim).filter { it.length > 3 }
        val sure = "maybe" !in ask
        val base = JSONObject().put("kind", kind).put("sure", sure)
            .put("amount", JSONObject.NULL).put("date", JSONObject.NULL).put("time", JSONObject.NULL).put("place", JSONObject.NULL)
        return when (kind) {
            "spend" -> {
                val line = lines.firstOrNull { AMOUNT.containsMatchIn(it) } ?: return null
                val amount = AMOUNT.find(line)!!.groupValues[1].replace(",", "").toDouble()
                val merchant = line.substringAfter(" to ", "").substringBefore(" on ").substringBefore(".").trim()
                base.put("amount", amount).put("title", merchant.ifBlank { "Spend" })
            }
            "event" -> {
                val line = lines.firstOrNull { DATE.containsMatchIn(it) } ?: return null
                val (day, month) = DATE.find(line)!!.destructured
                val date = Calendar.getInstance().let { now ->
                    "%d-%02d-%02d".format(now.get(Calendar.YEAR), MONTHS.indexOf(month.take(3).lowercase()) + 1, day.toInt())
                }
                val time = CLOCK.find(line)?.let { m ->
                    val hour = m.groupValues[1].toInt() % 12 + if (m.groupValues[3].lowercase() == "pm") 12 else 0
                    "%02d:%s".format(hour, m.groupValues[2])
                }
                base.put("title", line.substringBefore(" on ").take(80)).put("date", date)
                    .put("time", time ?: JSONObject.NULL)
                    .put("place", line.substringAfterLast(", ", "").ifBlank { null } ?: JSONObject.NULL)
            }
            else -> base.put("title", (lines.firstOrNull { "appointment" in it.lowercase() } ?: lines.firstOrNull() ?: return null)
                .substringBefore(" on ").take(80))
        }
    }

    /** "play lofi on youtube music" -> ("play lofi", "youtube music"). */
    private fun splitApp(ask: String): Pair<String, String?> {
        val match = APP.find(ask) ?: return ask to null
        return ask.substring(0, match.range.first) to match.groupValues[1]
    }

    private val APP = Regex(" (?:on|via|with|using|in) (whatsapp|telegram|signal|sms|messages|youtube music|youtube|spotify|gpay|google pay|phonepe|paytm|maps|google maps|gmail|uber|ola|chrome|calendar|contacts)$")
    private val MESSAGE = Regex("^(text|message|whatsapp) ([a-z]+) (?:that )?(.+)$")
    private val UPI = Regex("[a-z0-9.\\-_]{2,}@[a-z]{2,}")
    private val NUMBER = Regex("\\d+(?:\\.\\d+)?")
    private val EMAIL = Regex("[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}")
    private val AMOUNT = Regex("(?:rs\\.?|inr|₹)\\s?([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val DATE = Regex("(\\d{1,2}) (jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*", RegexOption.IGNORE_CASE)
    private val CLOCK = Regex("(\\d{1,2}):(\\d{2}) ?(am|pm)", RegexOption.IGNORE_CASE)
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
}

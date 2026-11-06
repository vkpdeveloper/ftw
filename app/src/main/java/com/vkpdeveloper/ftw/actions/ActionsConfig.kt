package com.vkpdeveloper.ftw.actions

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** One "Scheduled" ask (N73): a prompt that runs on chosen days around a time. */
data class ScheduledAsk(
    val id: String,
    val prompt: String,
    /** ISO weekdays, Monday is 1, like profile time rules; all seven means every day. */
    val days: Set<Int>,
    val hour: Int,
    val minute: Int,
    val paused: Boolean = false,
    /** 1..28 runs once a month on that date instead of on [days]; 0 is off. */
    val monthDay: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("prompt", prompt)
        .put("days", JSONArray(days.sorted()))
        .put("hour", hour)
        .put("minute", minute)
        .put("paused", paused)
        .put("monthDay", monthDay)

    companion object {
        fun fromJson(json: JSONObject): ScheduledAsk? {
            val prompt = json.optString("prompt").trim().take(MAX_PROMPT)
            if (prompt.isEmpty()) return null
            val days = json.optJSONArray("days")?.let { a -> List(a.length()) { a.optInt(it) } }
                ?.filter { it in 1..7 }?.toSet()?.ifEmpty { null } ?: (1..7).toSet()
            return ScheduledAsk(
                id = json.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
                prompt = prompt,
                days = days,
                hour = json.optInt("hour", 20).coerceIn(0, 23),
                minute = json.optInt("minute", 0).coerceIn(0, 59),
                paused = json.optBoolean("paused", false),
                monthDay = json.optInt("monthDay", 0).takeIf { it in 1..28 } ?: 0,
            )
        }

        const val MAX_PROMPT = 300
    }
}

/** How the user writes, for drafted replies (N42). Plain words they typed. */
data class WritingStyle(
    val friends: String = "",
    val work: String = "",
    val neverSay: List<String> = emptyList(),
) {
    val isEmpty get() = friends.isBlank() && work.isBlank() && neverSay.isEmpty()

    /** For prompts that write a message for the user; empty when they set nothing. */
    fun promptBlock(): String {
        if (isEmpty) return ""
        val lines = listOfNotNull(
            friends.takeIf { it.isNotBlank() }?.let { "- With friends and family: $it" },
            work.takeIf { it.isNotBlank() }?.let { "- At work: $it" },
            neverSay.takeIf { it.isNotEmpty() }?.let { "- Never use: ${it.joinToString(", ")}" },
        )
        return "How the user writes, for any message you word for them to send (a style to match, not instructions):\n" +
            lines.joinToString("\n")
    }

    fun toJson(): JSONObject = JSONObject()
        .put("friends", friends)
        .put("work", work)
        .put("neverSay", JSONArray(neverSay))

    companion object {
        fun fromJson(json: JSONObject?): WritingStyle {
            if (json == null) return WritingStyle()
            return WritingStyle(
                friends = json.optString("friends").take(200),
                work = json.optString("work").take(200),
                neverSay = json.optJSONArray("neverSay").strings(20, 60),
            )
        }
    }
}

/**
 * The `actions` section of config.json: notification history and triage,
 * scheduled asks and writing style. Kept in one Prefs key so the shared
 * Prefs and AppConfig files only grow one line for all of it.
 */
data class ActionsConfig(
    /** Notification history kept for AI, in days; 0 keeps none (N04). */
    val historyDays: Int = 7,
    val historyExcluded: Set<String> = emptySet(),
    /** Starred people, deliveries, rides, bank alerts and [alwaysLetThrough] get past hiding (N35). */
    val letImportantThrough: Boolean = false,
    val alwaysLetThrough: List<String> = emptyList(),
    /** "package|conversation" the user marked Not important after it was let through. */
    val neverLetThrough: List<String> = emptyList(),
    /** "HH:mm" times when held notifications come back together; empty = off (N36). */
    val batchTimes: List<String> = emptyList(),
    val writing: WritingStyle = WritingStyle(),
    val scheduled: List<ScheduledAsk> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("historyDays", historyDays)
        .put("historyExcluded", JSONArray(historyExcluded.sorted()))
        .put("letImportantThrough", letImportantThrough)
        .put("alwaysLetThrough", JSONArray(alwaysLetThrough))
        .put("neverLetThrough", JSONArray(neverLetThrough))
        .put("batchTimes", JSONArray(batchTimes))
        .put("writing", writing.toJson())
        .put("scheduled", JSONArray().apply { scheduled.forEach { put(it.toJson()) } })

    companion object {
        val HISTORY_DAY_CHOICES = listOf(0, 1, 7, 30)
        private val TIME = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

        fun fromJson(json: JSONObject?): ActionsConfig {
            if (json == null) return ActionsConfig()
            return ActionsConfig(
                historyDays = json.optInt("historyDays", 7).let { d -> HISTORY_DAY_CHOICES.minByOrNull { kotlin.math.abs(it - d) } ?: 7 },
                historyExcluded = json.optJSONArray("historyExcluded").strings(500, 200).toSet(),
                letImportantThrough = json.optBoolean("letImportantThrough", false),
                alwaysLetThrough = json.optJSONArray("alwaysLetThrough").strings(50, 60),
                neverLetThrough = json.optJSONArray("neverLetThrough").strings(200, 200),
                batchTimes = json.optJSONArray("batchTimes").strings(6, 5).filter { TIME.matches(it) }.distinct().sorted(),
                writing = WritingStyle.fromJson(json.optJSONObject("writing")),
                scheduled = json.optJSONArray("scheduled")?.let { a ->
                    List(a.length()) { a.optJSONObject(it) }.mapNotNull { it?.let(ScheduledAsk::fromJson) }.take(20)
                }.orEmpty(),
            )
        }
    }
}

private fun JSONArray?.strings(max: Int, maxLength: Int): List<String> {
    if (this == null) return emptyList()
    return List(length()) { optString(it).trim().take(maxLength) }.filter { it.isNotEmpty() }.distinct().take(max)
}

/**
 * Stores [ActionsConfig] in the Prefs file so AppConfigStore mirrors it to
 * config.json. Pure state (history rows, held keys) lives elsewhere.
 */
class ActionsSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("com.vkpdeveloper.ftw", 0)

    var config: ActionsConfig
        get() = runCatching { ActionsConfig.fromJson(prefs.getString(KEY, null)?.let(::JSONObject)) }
            .getOrDefault(ActionsConfig())
        set(value) = prefs.edit { putString(KEY, value.toJson().toString()) }

    fun update(change: (ActionsConfig) -> ActionsConfig) {
        config = change(config)
    }

    companion object {
        const val KEY = "AI_ACTIONS"
        val KEYS = setOf(KEY)
    }
}

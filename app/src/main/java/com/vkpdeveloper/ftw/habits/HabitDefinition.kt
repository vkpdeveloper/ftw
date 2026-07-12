package com.vkpdeveloper.ftw.habits

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * A single habit the user wants to track. Persisted in `config.json` under the
 * `habits` key so the user-facing list (name, schedule, ordering) lives with
 * the rest of the user-editable config. Per-day check-in events are NOT
 * stored here — those live in Room and are mirrored to `<root>/habit.json`.
 *
 * Constraints enforced at the editor:
 *  - [name]: lowercase, single word (no whitespace), trimmed
 *  - [startDate]: yyyy-MM-dd, today or in the future
 *  - [daysOfWeek]: at least one day, ISO weekday numbers (1=Mon..7=Sun)
 *  - At most 5 [enabled] habits at any time across the full list
 */
data class HabitDefinition(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** yyyy-MM-dd in the device's local time zone. */
    val startDate: String,
    val enabled: Boolean = true,
    /** Lower number = earlier in the day-sentence on home. */
    val order: Int = 0,
    /**
     * Days of the week this habit is scheduled for. ISO weekday numbers:
     * 1=Mon, 2=Tue, 3=Wed, 4=Thu, 5=Fri, 6=Sat, 7=Sun. Defaults to all 7
     * days for backward compatibility — habits saved before this field
     * existed are treated as "every day".
     *
     * Off-days are hidden from the home day-sentence, don't count toward
     * the 21-day cycle, and don't consume the per-cycle grace.
     */
    val daysOfWeek: Set<Int> = ALL_DAYS,
    /**
     * When true, marking the habit done prompts the user for a short
     * "How did it go?" note, stored on that day's check-in. Enable-only:
     * once on, the editor doesn't offer a way back off. Habits saved
     * before this field existed default to false.
     */
    val askHowItWent: Boolean = false,
    /**
     * "Must be done before" time of day as HH:mm (24h), or null when the
     * habit has no deadline. When set and the habit is still unmarked at
     * that time on a scheduled day, a reminder notification is posted.
     * Habits saved before this field existed default to null.
     */
    val doneBy: String? = null,
) {
    fun toJson(): JSONObject {
        val daysArr = JSONArray()
        daysOfWeek.sorted().forEach { daysArr.put(it) }
        return JSONObject()
            .put("id", id)
            .put("name", name)
            .put("startDate", startDate)
            .put("enabled", enabled)
            .put("order", order)
            .put("daysOfWeek", daysArr)
            .put("askHowItWent", askHowItWent)
            .put("doneBy", doneBy ?: JSONObject.NULL)
    }

    companion object {
        const val MAX_ENABLED = 5
        const val RECOMMENDED_ENABLED = 3
        const val CYCLE_LENGTH_DAYS = 21

        /** ISO weekday numbers for "every day". */
        val ALL_DAYS: Set<Int> = (1..7).toSet()

        fun fromJson(json: JSONObject): HabitDefinition? {
            val name = json.optString("name").trim()
            val startDate = json.optString("startDate").trim()
            if (name.isBlank() || !isValidName(name)) return null
            if (!isValidDate(startDate)) return null
            return HabitDefinition(
                id = json.optString("id").ifBlank { UUID.randomUUID().toString() },
                name = name,
                startDate = startDate,
                enabled = json.optBoolean("enabled", true),
                order = json.optInt("order", 0),
                daysOfWeek = parseDaysOfWeek(json.optJSONArray("daysOfWeek")),
                askHowItWent = json.optBoolean("askHowItWent", false),
                doneBy = json.optString("doneBy").takeIf { isValidDoneBy(it) },
            )
        }

        /** lowercase, single word, no whitespace, 1..24 chars. */
        fun isValidName(candidate: String): Boolean {
            if (candidate.isBlank()) return false
            if (candidate.length > 24) return false
            if (candidate.any { it.isWhitespace() }) return false
            return candidate.all { it.isLowerCase() || it.isDigit() }
        }

        fun isValidDate(candidate: String): Boolean {
            return Regex("""^\d{4}-\d{2}-\d{2}$""").matches(candidate)
        }

        fun isValidDaysOfWeek(candidate: Set<Int>): Boolean {
            if (candidate.isEmpty()) return false
            return candidate.all { it in 1..7 }
        }

        /** HH:mm, 24-hour clock. */
        fun isValidDoneBy(candidate: String?): Boolean {
            if (candidate.isNullOrBlank()) return false
            return Regex("""^([01]\d|2[0-3]):[0-5]\d$""").matches(candidate)
        }

        /**
         * Parse the `daysOfWeek` JSON array. Falls back to [ALL_DAYS] when
         * missing, malformed, or empty — that's the implicit value for
         * habits saved before this field existed.
         */
        private fun parseDaysOfWeek(arr: JSONArray?): Set<Int> {
            if (arr == null || arr.length() == 0) return ALL_DAYS
            val out = HashSet<Int>(7)
            for (i in 0 until arr.length()) {
                val v = arr.optInt(i, -1)
                if (v in 1..7) out.add(v)
            }
            return if (out.isEmpty()) ALL_DAYS else out
        }
    }
}

/**
 * Wrapper around the habits list, mirrored under the `habits` key in
 * `config.json`. Empty by default — disabled habits stay in the list so
 * their start dates and ordering are remembered if re-enabled.
 */
data class HabitsConfig(val items: List<HabitDefinition> = emptyList()) {
    fun toJson(): JSONArray = JSONArray().apply { items.forEach { put(it.toJson()) } }

    /** Sorted by [HabitDefinition.order] ascending; stable. */
    fun ordered(): List<HabitDefinition> = items.sortedBy { it.order }

    /** Returns enabled habits in display order. */
    fun enabledOrdered(): List<HabitDefinition> = ordered().filter { it.enabled }

    companion object {
        fun fromJson(array: JSONArray?): HabitsConfig {
            if (array == null) return HabitsConfig()
            val list = (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.let { HabitDefinition.fromJson(it) }
            }
            // Defensive: a hand-edited config.json could end up with two
            // habits sharing the same id (e.g. the user duplicated a row).
            // LazyColumn keys must be unique, so rewrite duplicates with a
            // fresh UUID rather than crashing the editor screen.
            val seen = HashSet<String>()
            val deduped = list.map { h ->
                if (seen.add(h.id)) h else h.copy(id = UUID.randomUUID().toString()).also { seen.add(it.id) }
            }
            return HabitsConfig(deduped)
        }
    }
}

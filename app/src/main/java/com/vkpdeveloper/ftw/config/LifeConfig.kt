package com.vkpdeveloper.ftw.config

import org.json.JSONArray
import org.json.JSONObject

/**
 * Wellbeing, home line and brief settings, as `life` in config.json.
 * Mirrored in Prefs as one JSON value ([com.vkpdeveloper.ftw.data.Prefs.lifeConfig]).
 */
data class LifeConfig(
    /** Apps that ask "What for?" before they open from FTW. */
    val whatForApps: List<String> = emptyList(),
    /** Package to minutes in the app before "Still on purpose?" shows. */
    val purposeCheck: Map<String, Int> = emptyMap(),
    /** Home line kinds (HomeLineKind ids) the user turned off. */
    val homeLineOff: List<String> = emptyList(),
    /** Merchants the subscription finder was told are not subscriptions. */
    val notSubscriptions: List<String> = emptyList(),
    /** The morning brief on the first home open after [morningFrom]. */
    val morningBrief: Boolean = true,
    /** Minutes after midnight. */
    val morningFrom: Int = 5 * 60,
    /** The evening wrap-up, off until turned on. */
    val eveningWrap: Boolean = false,
    /** Minutes after midnight. */
    val eveningAt: Int = 21 * 60,
    /** The weekly review file and its Sunday home line. */
    val weeklyReview: Boolean = true,
    /** One muted app name under Essentials when the next app is clear. */
    val nextAppHint: Boolean = true,
    /** Offer to make a profile switch automatic when it follows a pattern. */
    val profileHints: Boolean = true,
    /** A sleep line in the morning brief when last night was unusual (Health Connect). */
    val briefSleep: Boolean = false,
    /** A clue about unknown callers from texts, through the call screening role. */
    val callerHints: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("whatForApps", JSONArray(whatForApps))
        .put("purposeCheck", JSONObject().apply { purposeCheck.forEach { (k, v) -> put(k, v) } })
        .put("homeLineOff", JSONArray(homeLineOff))
        .put("notSubscriptions", JSONArray(notSubscriptions))
        .put("morningBrief", morningBrief)
        .put("morningFrom", morningFrom)
        .put("eveningWrap", eveningWrap)
        .put("eveningAt", eveningAt)
        .put("weeklyReview", weeklyReview)
        .put("nextAppHint", nextAppHint)
        .put("profileHints", profileHints)
        .put("briefSleep", briefSleep)
        .put("callerHints", callerHints)

    companion object {
        private const val DAY_MINUTES = 24 * 60

        fun fromJson(json: JSONObject?): LifeConfig {
            if (json == null) return LifeConfig()
            val defaults = LifeConfig()
            return LifeConfig(
                whatForApps = json.optJSONArray("whatForApps").strings(),
                purposeCheck = json.optJSONObject("purposeCheck")?.let { obj ->
                    obj.keys().asSequence().associateWith { obj.optInt(it) }.filterValues { it > 0 }
                } ?: emptyMap(),
                homeLineOff = json.optJSONArray("homeLineOff").strings(),
                notSubscriptions = json.optJSONArray("notSubscriptions").strings(),
                morningBrief = json.optBoolean("morningBrief", defaults.morningBrief),
                morningFrom = json.optInt("morningFrom", defaults.morningFrom).coerceIn(0, DAY_MINUTES - 1),
                eveningWrap = json.optBoolean("eveningWrap", defaults.eveningWrap),
                eveningAt = json.optInt("eveningAt", defaults.eveningAt).coerceIn(0, DAY_MINUTES - 1),
                weeklyReview = json.optBoolean("weeklyReview", defaults.weeklyReview),
                nextAppHint = json.optBoolean("nextAppHint", defaults.nextAppHint),
                profileHints = json.optBoolean("profileHints", defaults.profileHints),
                briefSleep = json.optBoolean("briefSleep", defaults.briefSleep),
                callerHints = json.optBoolean("callerHints", defaults.callerHints),
            )
        }

        fun parse(text: String): LifeConfig =
            if (text.isBlank()) LifeConfig() else runCatching { fromJson(JSONObject(text)) }.getOrDefault(LifeConfig())

        private fun JSONArray?.strings(): List<String> =
            if (this == null) emptyList() else List(length()) { optString(it) }.filter { it.isNotBlank() }
    }
}

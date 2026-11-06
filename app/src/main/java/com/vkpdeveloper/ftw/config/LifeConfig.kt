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
) {
    fun toJson(): JSONObject = JSONObject()
        .put("whatForApps", JSONArray(whatForApps))
        .put("purposeCheck", JSONObject().apply { purposeCheck.forEach { (k, v) -> put(k, v) } })

    companion object {
        fun fromJson(json: JSONObject?): LifeConfig {
            if (json == null) return LifeConfig()
            return LifeConfig(
                whatForApps = json.optJSONArray("whatForApps").strings(),
                purposeCheck = json.optJSONObject("purposeCheck")?.let { obj ->
                    obj.keys().asSequence().associateWith { obj.optInt(it) }.filterValues { it > 0 }
                } ?: emptyMap(),
            )
        }

        fun parse(text: String): LifeConfig =
            if (text.isBlank()) LifeConfig() else runCatching { fromJson(JSONObject(text)) }.getOrDefault(LifeConfig())

        private fun JSONArray?.strings(): List<String> =
            if (this == null) emptyList() else List(length()) { optString(it) }.filter { it.isNotBlank() }
    }
}

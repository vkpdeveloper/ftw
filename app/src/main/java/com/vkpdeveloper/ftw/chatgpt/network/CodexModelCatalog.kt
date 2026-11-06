package com.vkpdeveloper.ftw.chatgpt.network

import org.json.JSONObject

internal fun parseCodexModels(root: JSONObject): List<CodexModel> {
    val array = root.optJSONArray("models") ?: return emptyList()
    return (0 until array.length())
        .mapNotNull(array::optJSONObject)
        .filter { json ->
            json.optString("slug").isNotBlank() && json.optBoolean("supported_in_api", true) &&
                json.optString("visibility").let { it.isBlank() || it == "list" }
        }
        .sortedBy { it.optInt("priority", Int.MAX_VALUE) }
        .map { json ->
            val id = json.getString("slug")
            val levels = json.optJSONArray("supported_reasoning_levels")
            val efforts = if (levels == null) emptyList() else (0 until levels.length()).mapNotNull { index ->
                when (val item = levels.opt(index)) {
                    is JSONObject -> item.optString("effort").takeIf(String::isNotBlank)
                    is String -> item.takeIf(String::isNotBlank)
                    else -> null
                }
            }
            CodexModel(
                id = id,
                displayName = json.optString("display_name").ifBlank { id },
                description = json.optString("description").takeIf(String::isNotBlank),
                defaultReasoningEffort = json.optString("default_reasoning_level").takeIf(String::isNotBlank),
                supportedReasoningEfforts = efforts.distinct(),
                contextWindow = json.optLong("context_window", 0L).takeIf { it > 0 },
                acceptsImages = json.optJSONArray("input_modalities")
                    ?.let { modes -> (0 until modes.length()).any { modes.optString(it) == "image" } }
                    ?: true,
            )
        }.distinctBy { it.id }
}

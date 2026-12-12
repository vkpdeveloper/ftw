package com.vkpdeveloper.ftw.widgets

import org.json.JSONArray
import org.json.JSONObject

/** How a widget's colors are drawn on the Widgets page. */
enum class WidgetColors(val label: String) {
    /** Android 12+ dynamic color tokens mapped to FTW's background and ink. */
    MATCH("Match CalmOS"),
    /** Greyscale, then mapped to ink on the background, whatever the widget draws. */
    INK("Ink filter"),
    ORIGINAL("Original"),
}

/**
 * One widget on the Widgets page, in page order. [id] is an appWidgetId bound
 * to this device, so placements are app state, never config.json.
 */
data class WidgetPlacement(
    val id: Int,
    val spanX: Int,
    val spanY: Int,
    val colors: WidgetColors = WidgetColors.MATCH,
    val font: Boolean = false,
    val padding: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("spanX", spanX)
        .put("spanY", spanY)
        .put("colors", colors.name)
        .put("font", font)
        .put("padding", padding)

    companion object {
        fun listToJson(list: List<WidgetPlacement>): String =
            JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

        /** Unreadable entries are dropped; a broken string reads as an empty page. */
        fun listFromJson(raw: String?): List<WidgetPlacement> {
            if (raw.isNullOrBlank()) return emptyList()
            val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            return List(array.length()) { array.optJSONObject(it) }.mapNotNull { json ->
                if (json == null || !json.has("id")) return@mapNotNull null
                WidgetPlacement(
                    id = json.getInt("id"),
                    spanX = json.optInt("spanX", 4).coerceAtLeast(1),
                    spanY = json.optInt("spanY", 2).coerceAtLeast(1),
                    colors = WidgetColors.entries.firstOrNull { it.name == json.optString("colors") } ?: WidgetColors.MATCH,
                    font = json.optBoolean("font", false),
                    padding = json.optBoolean("padding", false),
                )
            }.distinctBy { it.id }
        }
    }
}

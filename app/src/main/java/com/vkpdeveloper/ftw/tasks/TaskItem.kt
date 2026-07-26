package com.vkpdeveloper.ftw.tasks

import org.json.JSONObject

/**
 * One task on one day.
 *
 * Tasks live in `<root>/tasks/YYYY-MM-DD.json` (mirrored into app storage so
 * home never blocks on SAF). A task that isn't finished by the end of its day
 * is rolled over to the next day the user opens the launcher: the original row
 * stays put with [rolledTo] stamped so history stays honest, and a copy lands
 * on the new day carrying [rolledFrom].
 */
data class TaskItem(
    val id: String,
    val text: String,
    val done: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
    val order: Int = 0,
    /** ISO date this task was originally created on, when it was rolled over. */
    val rolledFrom: String? = null,
    /** ISO date this task was rolled over to; the row is then history-only. */
    val rolledTo: String? = null,
) {
    /** Rows carried forward are kept for the record but never rendered. */
    val isActive: Boolean get() = rolledTo == null

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("text", text)
        .put("done", done)
        .put("createdAt", createdAt)
        .put("completedAt", completedAt ?: JSONObject.NULL)
        .put("order", order)
        .put("rolledFrom", rolledFrom ?: JSONObject.NULL)
        .put("rolledTo", rolledTo ?: JSONObject.NULL)

    companion object {
        const val MAX_TEXT_LENGTH = 200

        fun fromJson(json: JSONObject): TaskItem? {
            val id = json.optString("id").takeIf { it.isNotBlank() } ?: return null
            val text = json.optString("text").takeIf { it.isNotBlank() } ?: return null
            return TaskItem(
                id = id,
                text = text.take(MAX_TEXT_LENGTH),
                done = json.optBoolean("done", false),
                createdAt = json.optLong("createdAt", System.currentTimeMillis()),
                completedAt = json.optLong("completedAt").takeIf { it > 0L && !json.isNull("completedAt") },
                order = json.optInt("order", 0),
                rolledFrom = json.optString("rolledFrom").takeIf { it.isNotBlank() && !json.isNull("rolledFrom") },
                rolledTo = json.optString("rolledTo").takeIf { it.isNotBlank() && !json.isNull("rolledTo") },
            )
        }
    }
}

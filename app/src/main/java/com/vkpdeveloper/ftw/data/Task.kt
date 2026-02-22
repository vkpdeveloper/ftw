package com.vkpdeveloper.ftw.data

import org.json.JSONObject
import java.util.UUID

data class Task(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val isCompleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("text", text)
        put("isCompleted", isCompleted)
        put("createdAt", createdAt)
    }

    companion object {
        fun fromJson(json: JSONObject): Task = Task(
            id = json.getString("id"),
            text = json.getString("text"),
            isCompleted = json.optBoolean("isCompleted", false),
            createdAt = json.optLong("createdAt", System.currentTimeMillis())
        )
    }
}

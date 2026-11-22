package com.vkpdeveloper.ftw.actions

import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolSpec
import com.vkpdeveloper.ftw.chatgpt.tools.ToolApprovalPolicy
import org.json.JSONArray
import org.json.JSONObject

/**
 * Strict function definitions in ChatGptToolCatalog's shape: every property
 * required, nullable ones typed `[type, "null"]`, no extra keys.
 */
internal object ToolSpecs {
    fun spec(
        name: String,
        description: String,
        vararg properties: Pair<String, JSONObject>,
        approval: ToolApprovalPolicy = ToolApprovalPolicy.AUTOMATIC,
    ): ChatGptToolSpec {
        val parameters = JSONObject()
            .put("type", "object")
            .put("properties", JSONObject().apply { properties.forEach { (key, value) -> put(key, value) } })
            .put("required", JSONArray(properties.map { it.first }))
            .put("additionalProperties", false)
        return ChatGptToolSpec(
            name = name,
            definition = JSONObject()
                .put("type", "function")
                .put("name", name)
                .put("description", description)
                .put("parameters", parameters)
                .put("strict", true),
            approvalPolicy = approval,
        )
    }

    fun string(description: String, maxLength: Int): JSONObject = JSONObject()
        .put("type", "string")
        .put("description", description)
        .put("minLength", 1)
        .put("maxLength", maxLength)

    fun nullableString(description: String, maxLength: Int): JSONObject = JSONObject()
        .put("type", JSONArray().put("string").put("null"))
        .put("description", description)
        .put("maxLength", maxLength)

    fun nullableEnum(description: String, values: List<String>): JSONObject = JSONObject()
        .put("type", JSONArray().put("string").put("null"))
        .put("description", description)
        .put("enum", JSONArray(values).put(JSONObject.NULL))

    fun nullableNumber(description: String): JSONObject = JSONObject()
        .put("type", JSONArray().put("number").put("null"))
        .put("description", description)

    fun boolean(description: String): JSONObject = JSONObject()
        .put("type", "boolean")
        .put("description", description)

    fun enum(description: String, values: List<String>): JSONObject = JSONObject()
        .put("type", "string")
        .put("description", description)
        .put("enum", JSONArray(values))
}

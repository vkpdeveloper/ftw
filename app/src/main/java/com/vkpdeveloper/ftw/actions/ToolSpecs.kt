package com.vkpdeveloper.ftw.actions

import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolSpec
import com.vkpdeveloper.ftw.chatgpt.tools.ToolApprovalPolicy
import org.json.JSONArray
import org.json.JSONObject

/**
 * Strict function definitions for the actions and notification tools, in
 * the same shape as ChatGptToolCatalog's: every property required, nullable
 * ones typed `[type, "null"]`, no extra keys.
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
            .put("required", JSONArray().apply { properties.forEach { put(it.first) } })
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

    fun string(description: String, maxLength: Int = 120): JSONObject = JSONObject()
        .put("type", "string")
        .put("description", description)
        .put("minLength", 1)
        .put("maxLength", maxLength)

    fun nullableString(description: String, maxLength: Int = 120): JSONObject = JSONObject()
        .put("type", JSONArray().put("string").put("null"))
        .put("description", description)
        .put("maxLength", maxLength)

    fun enum(description: String, values: List<String>): JSONObject = JSONObject()
        .put("type", "string")
        .put("description", description)
        .put("enum", JSONArray(values))

    fun nullableEnum(description: String, values: List<String>): JSONObject = JSONObject()
        .put("type", JSONArray().put("string").put("null"))
        .put("description", description)
        .put("enum", JSONArray(values).put(JSONObject.NULL))

    fun integer(description: String, minimum: Int, maximum: Int): JSONObject = JSONObject()
        .put("type", "integer")
        .put("description", description)
        .put("minimum", minimum)
        .put("maximum", maximum)

    fun nullableInteger(description: String, minimum: Int, maximum: Int): JSONObject = JSONObject()
        .put("type", JSONArray().put("integer").put("null"))
        .put("description", description)
        .put("minimum", minimum)
        .put("maximum", maximum)

    fun nullableNumber(description: String): JSONObject = JSONObject()
        .put("type", JSONArray().put("number").put("null"))
        .put("description", description)

    fun boolean(description: String): JSONObject = JSONObject()
        .put("type", "boolean")
        .put("description", description)

    fun stringArray(description: String, minItems: Int, maxItems: Int, itemMaxLength: Int): JSONObject = JSONObject()
        .put("type", "array")
        .put("description", description)
        .put("minItems", minItems)
        .put("maxItems", maxItems)
        .put("items", JSONObject().put("type", "string").put("minLength", 1).put("maxLength", itemMaxLength))
}

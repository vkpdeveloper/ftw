package com.vkpdeveloper.ftw.chatgpt

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import org.json.JSONArray
import org.json.JSONObject

internal data class MeetYourBotUpdate(
    val persona: ChatGptPersona,
    val stage: MeetYourBotStage,
)

internal object MeetYourBotInterpreter {
    const val TOOL_NAME = "update_bot_setup"

    fun savedAnswerIndex(input: List<CodexInputItem>): Int? {
        val lastUser = input.indexOfLast { it is CodexInputItem.Message && it.role == "user" }
        if (lastUser < 0) return null
        val saved = input.indexOfLast { item ->
            item is CodexInputItem.ToolResult &&
                runCatching { JSONObject(item.output).optBoolean("ok") }.getOrDefault(false)
        }
        if (saved <= lastUser) return null
        return input.indexOfLast { it is CodexInputItem.ToolResult }
    }

    fun definitions(stage: MeetYourBotStage): JSONArray {
        if (stage == MeetYourBotStage.INTRO || stage == MeetYourBotStage.HANDOFF) return JSONArray()
        return JSONArray().put(
            JSONObject()
                .put("type", "function")
                .put("name", TOOL_NAME)
                .put("description", "Save an explicitly chosen setup answer, correction, or skip after understanding the user's message in conversation context. Never save a whole sentence as a name. Call before replying, at most once per user message. If unclear, ask a question without calling this tool.")
                .put("strict", true)
                .put("parameters", JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject()
                        .put("action", JSONObject()
                            .put("type", "string")
                            .put("enum", JSONArray(listOf("bot_name", "voice", "user_name", "birth_year", "skip"))))
                        .put("value", JSONObject()
                            .put("type", JSONArray(listOf("string", "null")))
                            .put("description", "Extracted name only, custom voice instructions, or four-digit birth year. Null for skip or a built-in voice. Preserve multiword names."))
                        .put("preset", JSONObject()
                            .put("type", JSONArray(listOf("string", "null")))
                            .put("enum", JSONArray(ChatGptPersonaPreset.entries.map { it.id } + JSONObject.NULL))
                            .put("description", "Voice preset for action voice; otherwise null. Use custom with specific style instructions for a voice outside the built-in choices.")))
                    .put("required", JSONArray(listOf("action", "value", "preset")))
                    .put("additionalProperties", false)),
        )
    }

    fun interpret(
        stage: MeetYourBotStage,
        persona: ChatGptPersona,
        arguments: JSONObject,
        nowYear: Int,
    ): MeetYourBotUpdate {
        require(stage != MeetYourBotStage.INTRO && stage != MeetYourBotStage.HANDOFF) { "Setup is not accepting answers." }
        val value = arguments.opt("value").let { if (it == JSONObject.NULL) null else it }
        val preset = arguments.opt("preset").let { if (it == JSONObject.NULL) null else it }
        require(value == null || value is String) { "value must be a string or null." }
        require(preset == null || preset is String) { "preset must be a string or null." }
        val text = (value as? String)?.trim().orEmpty()
        val action = arguments.getString("action")
        require(action == "voice" || preset == null) { "Only voice accepts a preset." }
        return when (action) {
            "bot_name" -> {
                require(text.isNotBlank() && text.length <= ChatGptPersona.MAX_BOT_NAME_LENGTH) { "Provide only the chosen bot name, up to 40 characters." }
                MeetYourBotUpdate(persona.copy(botName = text), if (stage == MeetYourBotStage.BOT_NAME) MeetYourBotStage.VOICE else stage)
            }
            "voice" -> {
                require(stage != MeetYourBotStage.BOT_NAME) { "Choose the bot name first." }
                val choice = ChatGptPersonaPreset.entries.firstOrNull { it.id == preset }
                    ?: error("Choose a valid voice preset.")
                require(choice != ChatGptPersonaPreset.CUSTOM || (text.isNotBlank() && text.length <= ChatGptPersona.MAX_CUSTOM_LENGTH)) { "A custom voice needs specific style instructions, up to 500 characters." }
                MeetYourBotUpdate(
                    persona.copy(preset = choice, customInstructions = if (choice == ChatGptPersonaPreset.CUSTOM) text else persona.customInstructions),
                    if (stage == MeetYourBotStage.VOICE) MeetYourBotStage.USER_NAME else stage,
                )
            }
            "user_name" -> {
                require(stage == MeetYourBotStage.USER_NAME || stage == MeetYourBotStage.USER_AGE) { "Choose a voice first." }
                require(text.isNotBlank() && text.length <= ChatGptPersona.MAX_USER_NAME_LENGTH) { "Provide only the user's chosen name, up to 60 characters." }
                MeetYourBotUpdate(persona.copy(userName = text), MeetYourBotStage.USER_AGE)
            }
            "birth_year" -> {
                require(stage == MeetYourBotStage.USER_AGE) { "Answer or skip the user name first." }
                val year = text.toIntOrNull()
                require(year != null && year in 1900..nowYear) { "Provide a valid birth year, not an age or a date sentence." }
                MeetYourBotUpdate(persona.copy(birthYear = year), MeetYourBotStage.HANDOFF)
            }
            "skip" -> {
                require(value == null && preset == null) { "Skip takes no value or preset." }
                when (stage) {
                    MeetYourBotStage.BOT_NAME -> MeetYourBotUpdate(persona, MeetYourBotStage.VOICE)
                    MeetYourBotStage.VOICE -> MeetYourBotUpdate(persona, MeetYourBotStage.HANDOFF)
                    MeetYourBotStage.USER_NAME -> MeetYourBotUpdate(persona.copy(userName = ""), MeetYourBotStage.USER_AGE)
                    MeetYourBotStage.USER_AGE -> MeetYourBotUpdate(persona.copy(birthYear = 0), MeetYourBotStage.HANDOFF)
                    else -> error("Setup is not accepting answers.")
                }
            }
            else -> error("Unknown setup action.")
        }
    }
}

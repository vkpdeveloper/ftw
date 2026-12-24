package com.vkpdeveloper.ftw.assistant

import org.json.JSONArray
import org.json.JSONObject

/** Tools confined to the one-shot assistant, including its native confirmation UI. */
internal object AssistantToolDefinitions {
    val definitions =
        listOf(
                definition(
                    "call_contact",
                    "Call a saved contact by name, or open the dialer with a number the user said. The phone finds the person, including family words like mom or papa, and always asks before it calls. Pass the name exactly as said, plus mobile, work or home when the user named one of their numbers. Never invent or look up a phone number.",
                    "query" to string(),
                ),
                definition(
                    "control_media",
                    "Control the current media session. Only playback controls, never search for or choose new content.",
                    "action" to string("play", "pause", "next", "previous"),
                ),
                definition(
                    "set_flashlight",
                    "Set the phone flashlight explicitly on or off.",
                    "enabled" to JSONObject().put("type", "boolean"),
                ),
                definition(
                    "open_settings",
                    "Open a phone settings page. For USB debugging, open developer options. Does not enable debugging or change settings.",
                    "page" to
                        string("developer", "general", "wifi", "bluetooth", "notification_access"),
                ),
                definition(
                    "set_habit_done",
                    "Mark or unmark today's existing habit by name. Does not create a habit, change its schedule or mark other dates.",
                    "query" to string(),
                    "done" to JSONObject().put("type", "boolean"),
                ),
                definition(
                    "finish_task",
                    "Mark one of today's open tasks done by its words. Asks which one when several are close.",
                    "query" to string(),
                ),
                definition(
                    "log_spend",
                    "Log money the user just spent. Opens the spend card prefilled so the user picks a category and saves.",
                    "amount" to JSONObject().put("type", "number").put("exclusiveMinimum", 0),
                    "note" to JSONObject().put("type", JSONArray(listOf("string", "null"))).put("maxLength", 80),
                ),
                definition(
                    SEND_TO_COMPUTER,
                    "Send text or a link to the user's connected computer when they say 'send this to my computer'. A link opens in the computer's browser; other text lands on its clipboard. Use the exact text from the request or <screen>.",
                    "text" to JSONObject().put("type", "string").put("minLength", 1).put("maxLength", 4000),
                ),
                definition(
                    SAVE_FROM_SCREEN,
                    "Save something from <screen> when the user says 'add this as a task', 'log this spend' or 'put this on my calendar'. Read the fields from the screen; never invent them.",
                    "kind" to string("task", "spend", "event"),
                    "title" to JSONObject().put("type", "string").put("minLength", 1).put("maxLength", 200)
                        .put("description", "Task text, merchant, or event title."),
                    "amount" to nullable("number", "Spend amount as shown, else null."),
                    "date" to nullable("string", "YYYY-MM-DD from the screen, else null."),
                    "time" to nullable("string", "HH:MM 24-hour from the screen, else null."),
                    "place" to nullable("string", "Event place from the screen, else null."),
                    "sure" to JSONObject().put("type", "boolean")
                        .put("description", "False when any field was a guess or the screen shows several candidates."),
                ),
            )
            .associateBy { it.getString("name") }

    const val SAVE_FROM_SCREEN = "save_from_screen"
    const val SEND_TO_COMPUTER = "send_to_computer"

    private fun nullable(type: String, description: String) =
        JSONObject().put("type", JSONArray(listOf(type, "null"))).put("description", description)

    private fun string(vararg choices: String) =
        JSONObject().put("type", "string").apply {
            if (choices.isEmpty()) {
                put("minLength", 1)
                put("maxLength", 80)
            } else put("enum", JSONArray(choices.toList()))
        }

    private fun definition(
        name: String,
        description: String,
        vararg properties: Pair<String, JSONObject>,
    ) =
        JSONObject()
            .put("type", "function")
            .put("name", name)
            .put("description", description)
            .put("strict", true)
            .put(
                "parameters",
                JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject().apply { properties.forEach { (k, v) -> put(k, v) } },
                    )
                    .put("required", JSONArray(properties.map { it.first }))
                    .put("additionalProperties", false),
            )
}

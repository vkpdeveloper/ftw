package com.vkpdeveloper.ftw.assistant

import org.json.JSONArray
import org.json.JSONObject

/** Tools confined to the one-shot assistant, including its native confirmation UI. */
internal object AssistantToolDefinitions {
    val definitions =
        listOf(
                definition(
                    "call_contact",
                    "Call a saved contact by name. The device matches names and asks for confirmation for weak matches or multiple numbers. Never invent a phone number. If call permission is missing, opens the dialer for the user to call.",
                    "query" to string(),
                ),
                definition(
                    "reply_to_message",
                    "Reply to a chat whose message notification is still showing, through that app's own reply. Use search_notifications to read messages first when needed. The reply and who it goes to are shown and read out; nothing is sent until the user says send. Only when the user asks to reply.",
                    "to" to string(),
                    "text" to JSONObject().put("type", "string").put("minLength", 1).put("maxLength", 500),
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
                    "name_contact",
                    "Remember who the user means by a word like mom or boss, when they say so (\"my mom is Priya\"). Matches a saved contact; later calls to that word reach them.",
                    "relation" to string(),
                    "name" to string(),
                ),
                definition(
                    "quick_setting",
                    "Change media volume (up, down, mute, unmute) or Do Not Disturb (on, off), or open the Wi-Fi or Bluetooth panel. Android lets only the user switch Wi-Fi and Bluetooth, so those open the panel.",
                    "action" to string("volume_up", "volume_down", "mute", "unmute", "dnd_on", "dnd_off", "wifi", "bluetooth"),
                ),
                definition(
                    "log_spend",
                    "Log money the user just spent. Opens FTW's spend card prefilled so the user can pick a category and save.",
                    "amount" to JSONObject().put("type", "number").put("exclusiveMinimum", 0),
                    "note" to JSONObject().put("type", JSONArray(listOf("string", "null"))).put("maxLength", 80),
                ),
            )
            .associateBy { it.getString("name") }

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

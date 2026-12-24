package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.actions.PhoneControls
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
                    "set_volume",
                    "Change the volume of music, videos and other media. Use up or down for one step louder or quieter, set with a percent for a level, and mute or unmute for the sound.",
                    "action" to string("up", "down", "set", "mute", "unmute"),
                    "percent" to nullable("integer", "0 to 100, only with set. Else null."),
                ),
                definition(
                    "set_do_not_disturb",
                    "Turn Do Not Disturb on or off. For a focus session use set_deep_mode instead.",
                    "enabled" to JSONObject().put("type", "boolean"),
                ),
                definition(
                    "turn_off_alarm",
                    "Turn off the next alarm that would ring. The phone says which alarm it is and asks first. For any other alarm, use show_clock.",
                ),
                definition(
                    "show_clock",
                    "Show the user's alarms or timers in the clock app. Also use it to stop, pause or change a timer: only the user can do that there.",
                    "page" to string("alarms", "timers"),
                ),
                definition(
                    "show_recent_calls",
                    "Open the phone app's recent calls, for redial or calling back the last number. The user picks the call there.",
                ),
                definition(
                    "open_settings",
                    "Open a phone settings page. Use display for brightness, battery for battery saver, and developer for USB debugging. Does not change any setting.",
                    "page" to string(*PhoneControls.pages.keys.toTypedArray()),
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

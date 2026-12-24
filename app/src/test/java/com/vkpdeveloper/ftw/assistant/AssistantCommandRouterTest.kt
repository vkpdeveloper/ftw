package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.chatgpt.tools.ClockRequest
import org.junit.Assert.*
import org.junit.Test

class AssistantCommandRouterTest {
    @Test
    fun `clear commands have local routes`() {
        val examples =
            mapOf(
                "please play the next song" to "control_media",
                "previous song" to "control_media",
                "pause song" to "control_media",
                "resume music" to "control_media",
                "Open maybe Instagram" to "open_app",
                "open work WhatsApp" to "open_app",
                "call Shubho Bannergi" to "call_contact",
                "turn on flashlight" to "set_flashlight",
                "switch torch off" to "set_flashlight",
                "turn on deep mode" to "set_deep_mode",
                "disable focus mode" to "set_deep_mode",
                "open USB debugging" to "open_settings",
                "complete habit Reading" to "set_habit_done",
                "mark Reading as done" to "set_habit_done",
                "Add task Buy Milk" to "add_tasks",
            )
        examples.forEach { (text, name) ->
            assertEquals(text, name, AssistantCommandRouter.parse(text)?.name)
        }
        assertEquals(
            "developer",
            AssistantCommandRouter.parse("open USB debugging")!!.arguments.getString("page"),
        )
        assertEquals(
            "work",
            AssistantCommandRouter.parse("open work WhatsApp")!!.arguments.getString("profile"),
        )
    }

    @Test
    fun `phone controls have local routes`() {
        fun parsed(text: String) = AssistantCommandRouter.parse(text)?.let { it.name to it.arguments.toString() }
        mapOf(
            "volume up" to ("set_volume" to """{"action":"up","percent":null}"""),
            "turn the volume up a bit" to ("set_volume" to """{"action":"up","percent":null}"""),
            "Okay, make it louder please" to ("set_volume" to """{"action":"up","percent":null}"""),
            "turn it down" to ("set_volume" to """{"action":"down","percent":null}"""),
            "set the volume to 40%" to ("set_volume" to """{"action":"set","percent":40}"""),
            "volume seventy" to ("set_volume" to """{"action":"set","percent":70}"""),
            "turn the volume down to twenty five percent" to ("set_volume" to """{"action":"set","percent":25}"""),
            "volume to a hundred" to ("set_volume" to """{"action":"set","percent":100}"""),
            "full volume" to ("set_volume" to """{"action":"set","percent":100}"""),
            "mute" to ("set_volume" to """{"action":"mute","percent":null}"""),
            "turn on the sound" to ("set_volume" to """{"action":"unmute","percent":null}"""),
            "do not disturb" to ("set_do_not_disturb" to """{"enabled":true}"""),
            "turn off do not disturb" to ("set_do_not_disturb" to """{"enabled":false}"""),
            "open do not disturb settings" to ("open_settings" to """{"page":"do_not_disturb"}"""),
            "cancel my alarm" to ("turn_off_alarm" to "{}"),
            "open my alarms" to ("show_clock" to """{"page":"alarms"}"""),
            "stop the timer" to ("show_clock" to """{"page":"timers"}"""),
            "redial" to ("show_recent_calls" to "{}"),
            "call history" to ("show_recent_calls" to "{}"),
            "show my missed calls" to ("show_recent_calls" to "{}"),
            "brightness up" to ("open_settings" to """{"page":"display"}"""),
            "open sound settings" to ("open_settings" to """{"page":"sound"}"""),
            "turn on Wi-Fi" to ("open_settings" to """{"page":"wifi"}"""),
            "turn airplane mode off" to ("open_settings" to """{"page":"airplane_mode"}"""),
            "disable battery saver" to ("open_settings" to """{"page":"battery"}"""),
            "call mom at work" to ("call_contact" to """{"query":"mom at work"}"""),
            "call an ambulance" to ("call_contact" to """{"query":"ambulance"}"""),
            "call the police now" to ("call_contact" to """{"query":"police"}"""),
            "call mom on her mobile" to ("call_contact" to """{"query":"mom on her mobile"}"""),
        ).forEach { (text, command) -> assertEquals(text, command, parsed(text)) }
        listOf(
            "volume 140",
            "volume up and call mom",
            "turn up the volume at 7",
            "do not turn on do not disturb",
            "turn on do not disturb until 7",
            "cancel all my alarms",
            "cancel my 7 am alarm",
            "turn off my alarm tomorrow",
            "call mom at 7",
            "call mom at the office party",
            "call him back",
            "turn on wifi and bluetooth",
        ).forEach { assertNull(textWithRoute(it), AssistantCommandRouter.parse(it)) }
    }

    @Test
    fun `all personal queries and complex actions go to AI`() {
        listOf(
                "today's spending",
                "Tell me about my weekly spending",
                "Tell me about my weekly spend",
                "Tell me about the last 7 days what did I spend",
                "budget left",
                "battery",
                "screen time today",
                "reply to mommy",
                "turn on lights in the bedroom",
                "open Snapchat and call Mommy",
                "do not open WhatsApp",
                "mark Reading not done",
                "complete habit Reading on Friday",
                "open WhatsApp to send a message",
                "call Mommy in 5 minutes",
                "set an alarm",
                "set alarm at 7 tomorrow",
                "set alarm at 7 every Monday",
                "set alarm at 7 in the morning pm",
                "set alarm at quarter past seven",
                "start a timer for a while",
                "set a timer for 0 minutes",
                "start a timer for 999999999999999999999 hours",
                "set a timer for 25 hours",
                "start timer for 2.5 minutes",
                "start timer for 2 minutes 3 minutes",
                "add task buy bread, collect milk",
                "add task buy bread\ncollect milk",
                "add task buy bread and collect milk",
                "add task send the report tomorrow",
                "play a song by Taylor Swift",
                "pause song in 5 minutes",
            )
            .forEach { assertNull(textWithRoute(it), AssistantCommandRouter.parse(it)) }
    }

    @Test
    fun `the words people start and end with change nothing`() {
        fun parsed(text: String) = AssistantCommandRouter.parse(text, "Ponshi")?.let { it.name to it.arguments.toString() }
        listOf(
            "call mom", "open WhatsApp", "start a timer for 5 minutes", "set an alarm for 7 am", "turn on the flashlight",
            "next song", "pause", "add task Buy Milk", "spent 40 on tea", "deep mode on",
        ).forEach { plain ->
            val expected = requireNotNull(parsed(plain)) { plain }
            listOf(
                "okay $plain", "ok, $plain", "Okay. $plain.", "hey $plain", "$plain please", "okay $plain please", "please $plain",
                "can you $plain", "could you please $plain?", "would you $plain", "will you $plain please", "I want to $plain",
                "I need to $plain", "I'd like to $plain", "I want you to $plain", "just $plain", "um, $plain", "Ponshi $plain", "Ponshi, $plain",
                "hey Ponshi $plain", "okay Ponshi can you $plain please", "hi Ponshi, $plain, thank you", "hey ponchi $plain",
            ).forEach { assertEquals(it, expected, parsed(it)) }
        }
        listOf("call mom for me", "call mom now", "okay just call mom for me now please").forEach { assertEquals(it, parsed("call mom"), parsed(it)) }
        // The words of a task are the user's own.
        assertEquals("[\"Book a cab for me\"]", AssistantCommandRouter.parse("add task Book a cab for me")!!.arguments.getJSONArray("tasks").toString())
    }

    @Test
    fun `half understood requests are never swallowed`() {
        listOf(
            "call", "okay call", "call me", "call me later", "call me a cab", "call her", "call him back", "call it a day", "call a cab", "call the number on screen",
            "call mom and dad", "call mom if she is free", "call mom or dad", "call mom tomorrow", "can you call", "can you call mom when I get home",
            "who called me", "did mom call", "should I call mom", "I called mom", "I want to know who called", "I need to buy milk", "don't call mom",
            "okay so I was thinking about mom", "call settings", "open it", "open a new tab", "open the door for him if he rings",
            "can you open", "hey Ponshi", "Ponshi", "okay", "please", "hey there call it off", "hey mom called",
        ).forEach { assertNull(it, AssistantCommandRouter.parse(it, "Ponshi")) }
        // A contact who shares the bot's name can still be called.
        assertEquals("ponshi", AssistantCommandRouter.parse("call Ponshi", "Ponshi")!!.arguments.getString("query"))
    }

    private fun textWithRoute(text: String) = "$text should use AI"

    @Test
    fun `alarm parser keeps nearest and explicit periods`() {
        listOf(
                "set alarm at 7" to "nearest",
                "set an alarm at seven" to "nearest",
                "set alarm at 7:00 morning" to "am",
                "set alarm for 7 this evening" to "pm",
                "set alarm at 2 at night" to "am",
                "set alarm at 7 at night" to "pm",
                "set alarm at noon" to "pm",
                "set alarm at midnight" to "am",
                "set alarm at 19:30" to "24_hour",
                "set alarm at 00:30" to "24_hour",
            )
            .forEach { (text, period) ->
                val command = requireNotNull(AssistantCommandRouter.parse(text)) { text }
                assertEquals(text, period, command.arguments.getString("period"))
                ClockRequest.parse(command.name, command.arguments)
            }
        listOf("set alarm at 24:00", "set alarm at 7:99", "set alarm at 19 am").forEach {
            assertNull(AssistantCommandRouter.parse(it))
        }
    }

    @Test
    fun `an alarm in or after a duration stays an alarm`() {
        listOf(
                "set an alarm after 45 mins" to 45,
                "set alarm in 2 hours" to 120,
                "set an alarm for 45 minutes" to 45,
                "set an alarm in one hour thirty minutes" to 90,
            )
            .forEach { (text, minutes) ->
                val command = requireNotNull(AssistantCommandRouter.parse(text)) { text }
                assertEquals(text, "set_alarm", command.name)
                assertEquals(text, minutes, command.arguments.getInt("in_minutes"))
                ClockRequest.parse(command.name, command.arguments)
            }
        // A clock time after "for" is still a clock time.
        assertEquals("nearest", AssistantCommandRouter.parse("set an alarm for 7")?.arguments?.getString("period"))
        assertFalse(AssistantCommandRouter.parse("set an alarm for 7")!!.arguments.has("in_minutes"))
    }

    @Test
    fun `timer units and word numbers produce seconds`() {
        listOf(
                "set timer for five minutes" to 300,
                "start a 5-minute timer" to 300,
                "start timer for 1 hour 20 minutes 30 seconds" to 4830,
                "set a timer for twenty five seconds" to 25,
                "start timer for 24 hours" to 86400,
            )
            .forEach { (text, seconds) ->
                val command = requireNotNull(AssistantCommandRouter.parse(text)) { text }
                assertEquals(text, seconds, command.arguments.getInt("seconds"))
                ClockRequest.parse(command.name, command.arguments)
            }
    }

    @Test
    fun `task spelling survives polite wrappers and repeated whitespace`() {
        assertEquals(
            "Buy Milk",
            AssistantCommandRouter.parse("Please add a task Buy   Milk please!")!!
                .arguments
                .getJSONArray("tasks")
                .getString(0),
        )
    }

    @Test
    fun `stop is about what is ringing`() {
        fun parsed(text: String, ringing: Boolean) = AssistantCommandRouter.parse(text, ringing = ringing)?.name
        listOf("stop", "okay stop it", "turn it off please", "turn that off", "stop the alarm", "turn off the timer", "cancel my timer", "stop ringing",
            "stop stop", "dismiss", "dismiss the alarm", "cancel it", "alarm band karo", "band kar do", "अलार्म बंद करो")
            .forEach { assertEquals(it, "turn_off_alarm", parsed(it, ringing = true)) }
        assertEquals("control_media", parsed("stop the music", ringing = true))
        listOf("leave it", "snooze", "stop it at 7").forEach { assertNotEquals(it, "turn_off_alarm", parsed(it, ringing = true)) }
        listOf("stop", "stop it", "turn it off", "turn off the timer", "cancel", "band karo").forEach { assertNotEquals(it, "turn_off_alarm", parsed(it, ringing = false)) }
    }

    @Test
    fun `spending and finished tasks route locally`() {
        val spend = AssistantCommandRouter.parse("I spent 1,250 on groceries")!!
        assertEquals("log_spend", spend.name)
        assertEquals(1250.0, spend.arguments.getDouble("amount"), 0.0)
        assertEquals("groceries", spend.arguments.getString("note"))
        assertEquals(130488.0, AssistantCommandRouter.parse("paid ₹1,30,488")!!.arguments.getDouble("amount"), 0.0)
        assertTrue(AssistantCommandRouter.parse("spent 40")!!.arguments.isNull("note"))
        val task = AssistantCommandRouter.parse("done with buy milk")!!
        assertEquals("finish_task", task.name)
        assertEquals("buy milk", task.arguments.getString("query"))
        // Other days and several items are the model's job.
        assertNull(AssistantCommandRouter.parse("spent 200 yesterday on fuel"))
        assertNull(AssistantCommandRouter.parse("spent 50 on tea and 30 on snacks"))
        assertNull(AssistantCommandRouter.parse("done with milk and eggs"))
    }
}

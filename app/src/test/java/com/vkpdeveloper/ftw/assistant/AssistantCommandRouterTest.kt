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
    fun `a timed focus sentence starts deep mode with its end and task`() {
        val command = AssistantCommandRouter.parse("focus on my thesis for 2 hours")!!
        assertEquals("set_deep_mode", command.name)
        assertTrue(command.arguments.getBoolean("active"))
        assertEquals(120, command.arguments.getInt("minutes"))
        assertEquals("my thesis", command.arguments.getString("description"))
        // Without a time the AI picks the apps the task needs.
        assertNull(AssistantCommandRouter.parse("focus on my thesis"))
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
                "Can you open Instagram",
                "do not open WhatsApp",
                "mark Reading not done",
                "complete habit Reading on Friday",
                "open WhatsApp to send a message",
                "call Mommy in 5 minutes",
                "set an alarm",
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
    fun `spending and finished tasks route locally`() {
        val spend = AssistantCommandRouter.parse("I spent 1,250 on groceries")!!
        assertEquals("log_spend", spend.name)
        assertEquals(1250.0, spend.arguments.getDouble("amount"), 0.0)
        assertEquals("groceries", spend.arguments.getString("note"))
        assertTrue(AssistantCommandRouter.parse("spent 40")!!.arguments.isNull("note"))
        val task = AssistantCommandRouter.parse("done with buy milk")!!
        assertEquals("finish_task", task.name)
        assertEquals("buy milk", task.arguments.getString("query"))
        // Other days and several items are the model's job.
        assertNull(AssistantCommandRouter.parse("spent 200 yesterday on fuel"))
        assertNull(AssistantCommandRouter.parse("spent 50 on tea and 30 on snacks"))
        assertNull(AssistantCommandRouter.parse("done with milk and eggs"))
    }

    @Test
    fun `alarms for tomorrow, weekdays and in a while stay local`() {
        val evening = java.util.Calendar.getInstance().apply {
            clear()
            set(2026, java.util.Calendar.NOVEMBER, 7, 21, 0, 0)
        }
        val tomorrow = AssistantCommandRouter.parse("alarm 6 tomorrow", evening)!!
        assertEquals("set_alarm", tomorrow.name)
        assertEquals("am", tomorrow.arguments.getString("period"))
        // 10 PM is still ahead today, so an alarm would ring tonight: ask the model instead.
        assertNull(AssistantCommandRouter.parse("set alarm at 10 pm tomorrow", evening))
        val weekdays = AssistantCommandRouter.parse("set an alarm for 7 every weekday", evening)!!
        assertEquals("[2,3,4,5,6]", weekdays.arguments.getJSONArray("days").toString())
        assertEquals(7, AssistantCommandRouter.parse("alarm 7 am daily", evening)!!.arguments.getJSONArray("days").length())
        val soon = AssistantCommandRouter.parse("alarm in 90 minutes", evening)!!
        assertEquals(22, soon.arguments.getInt("hour"))
        assertEquals(30, soon.arguments.getInt("minute"))
        assertEquals("24_hour", soon.arguments.getString("period"))
        assertNull(AssistantCommandRouter.parse("set alarm at 7 every Monday", evening))
    }

    @Test
    fun `volume, do not disturb and radio panels route locally`() {
        val examples =
            mapOf(
                "volume up" to "volume_up",
                "turn the volume down" to "volume_down",
                "mute" to "mute",
                "turn on do not disturb" to "dnd_on",
                "dnd off" to "dnd_off",
                "turn off wifi" to "wifi",
                "bluetooth on" to "bluetooth",
            )
        examples.forEach { (text, action) ->
            val command = AssistantCommandRouter.parse(text)
            assertEquals(text, "quick_setting", command?.name)
            assertEquals(text, action, command!!.arguments.getString("action"))
        }
    }

    @Test
    fun `only relation words can be taught as contact names`() {
        val taught = AssistantCommandRouter.parse("My mom is Priya Sharma")!!
        assertEquals("name_contact", taught.name)
        assertEquals("mom", taught.arguments.getString("relation"))
        assertEquals("priya sharma", taught.arguments.getString("name"))
        assertNotEquals("name_contact", AssistantCommandRouter.parse("the sky is blue")?.name)
        assertNotEquals("name_contact", AssistantCommandRouter.parse("what is my mom's birthday")?.name)
    }

    @Test
    fun `common hindi commands route locally`() {
        val call = AssistantCommandRouter.parse("मम्मी को कॉल करो")!!
        assertEquals("call_contact", call.name)
        assertEquals("मम्मी", call.arguments.getString("query"))
        assertTrue(AssistantCommandRouter.parse("टॉर्च चालू करो")!!.arguments.getBoolean("enabled"))
        assertFalse(AssistantCommandRouter.parse("torch band karo")!!.arguments.getBoolean("enabled"))
        assertEquals(300, AssistantCommandRouter.parse("5 मिनट का टाइमर लगाओ")!!.arguments.getInt("seconds"))
        val alarm = AssistantCommandRouter.parse("सुबह ६ बजे का अलार्म लगाओ")!!
        assertEquals("set_alarm", alarm.name)
        assertEquals(6, alarm.arguments.getInt("hour"))
        assertEquals("am", alarm.arguments.getString("period"))
        assertEquals("whatsapp", AssistantCommandRouter.parse("WhatsApp kholo")!!.arguments.getString("query"))
        // Devanagari app names can't match Latin labels; the model handles them.
        assertNull(AssistantCommandRouter.parse("व्हाट्सएप खोलो"))
    }
}

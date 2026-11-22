package com.vkpdeveloper.ftw.chatgpt.tools

import com.vkpdeveloper.ftw.assistant.AssistantCommandRouter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepModeRequestTest {

    @Test
    fun `the tool takes the goal and the length`() {
        val args = JSONObject().put("active", true).put("goal", " Writing the report ").put("minutes", 50).put("description", JSONObject.NULL)
        assertEquals(DeepModeRequest("Writing the report", 50), deepModeRequest(args))
    }

    @Test
    fun `no length means 25 and odd lengths snap`() {
        val none = JSONObject().put("active", true).put("goal", JSONObject.NULL).put("minutes", JSONObject.NULL)
        assertEquals(DeepModeRequest("", 25), deepModeRequest(none))
        // Older calls without the new keys still start.
        assertEquals(DeepModeRequest("", 25), deepModeRequest(JSONObject().put("active", true)))
        assertEquals(50, deepModeRequest(JSONObject().put("minutes", 45)).minutes)
    }

    @Test
    fun `the assistant hears a length and what it is for`() {
        val command = AssistantCommandRouter.parse("Deep mode for 50 minutes, writing the report")!!
        assertEquals("set_deep_mode", command.name)
        assertTrue(command.arguments.getBoolean("active"))
        assertEquals(DeepModeRequest("Writing the report", 50), deepModeRequest(command.arguments))

        val short = AssistantCommandRouter.parse("start a 90 minute focus mode")!!
        assertEquals(DeepModeRequest("", 90), deepModeRequest(short.arguments))

        val plain = AssistantCommandRouter.parse("turn on deep mode")!!
        assertEquals(DeepModeRequest("", 25), deepModeRequest(plain.arguments))
        assertEquals(false, AssistantCommandRouter.parse("deep mode off")!!.arguments.getBoolean("active"))
    }

    @Test
    fun `lengths said another way go to AI instead of a guess`() {
        assertNull(AssistantCommandRouter.parse("deep mode for an hour"))
        assertNull(AssistantCommandRouter.parse("deep mode for 50 minutes and then remind me"))
        assertNull(AssistantCommandRouter.parse("deep mode until 5"))
    }
}

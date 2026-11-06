package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.config.AppConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiFoundationsTest {
    @Test
    fun `ai settings round trip through config json`() {
        val ai = AiConfig(
            mode = AiMode.LOCAL,
            scopes = setOf(AiScope.MONEY, AiScope.CALENDAR),
            hideNumbers = false,
            dailyLimit = 50,
            quick = AiRoute(AiProviderId.ON_DEVICE),
            thinking = AiRoute(AiProviderId.ANTHROPIC, "claude-sonnet-5-5"),
            onDeviceUse = setOf("quick", "rewrite"),
            activityDays = 14,
        )
        val restored = AppConfig.fromJson(JSONObject(AppConfig(ai = ai).toJson().toString())).ai
        assertEquals(ai, restored)
    }

    @Test
    fun `a file from before the ai switch leaves ai alone`() {
        assertNull(AppConfig.fromJson(JSONObject("{}")).ai)
    }

    @Test
    fun `missing scopes fall back to their defaults one by one`() {
        val config = AiConfig.fromJson(JSONObject("""{"mode":"on","scopes":{"notifications":true}}"""))
        assertTrue(AiScope.NOTIFICATIONS in config.scopes)
        assertTrue(AiScope.MONEY in config.scopes)
        assertFalse(AiScope.LOCATION in config.scopes)
    }

    @Test
    fun `risk follows the arguments for mixed tools`() {
        assertEquals(AiRisk.REVERSIBLE, AiTools.risk("update_task", JSONObject().put("action", "rename")))
        assertEquals(AiRisk.CONFIRM, AiTools.risk("update_task", JSONObject().put("action", "delete")))
        assertEquals(AiRisk.CONFIRM, AiTools.risk("run_system_command", JSONObject().put("command", "lock")))
        assertEquals(AiRisk.READ, AiTools.risk("run_system_command", JSONObject().put("command", "torch")))
        assertEquals(AiRisk.CONFIRM, AiTools.risk("a_tool_nobody_listed", null))
    }

    @Test
    fun `tools for scopes that are off never reach the request`() {
        val defs = JSONArray(listOf("get_spend_summary", "add_tasks", "get_screen_time").map { JSONObject().put("name", it) })
        val names = AiTools.filter(defs, setOf(AiScope.TASKS)).let { a -> List(a.length()) { a.getJSONObject(it).getString("name") } }
        assertEquals(listOf("add_tasks", "get_screen_time"), names)
    }

    @Test
    fun `adding tasks says which ones and undoes by deleting them`() {
        val data = JSONObject()
            .put("date", "2026-11-07")
            .put("tasks", JSONArray().put(JSONObject().put("id", "a").put("text", "Buy milk")).put(JSONObject().put("id", "b").put("text", "Call the bank")))
        val (text, undo) = AiReceipts.forTool("add_tasks", JSONObject(), data)!!
        assertTrue(text, text.contains("“Buy milk” and “Call the bank”"))
        assertEquals("delete_tasks", undo!!.kind)
        assertEquals(listOf("a", "b"), undo.args.getJSONArray("ids").let { a -> List(a.length()) { a.getString(it) } })
        assertNull(AiReceipts.forTool("list_tasks", JSONObject(), JSONObject()))
    }

    @Test
    fun `activity line names what was sent, not the content`() {
        val request = CodexResponseRequest(
            model = "m",
            instructions = "",
            input = listOf(
                CodexInputItem.Message("user", "how much did I spend"),
                CodexInputItem.Raw("""{"type":"function_call","call_id":"c1","name":"get_spend_summary","arguments":"{}"}"""),
                CodexInputItem.ToolResult("c1", "{}"),
            ),
        )
        assertEquals("Your question, Money: 1 lookup, Screen text", AiClient.describe(request, listOf("Screen text")))
    }
}

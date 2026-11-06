package com.vkpdeveloper.ftw.chatgpt.tools

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatGptToolCatalogTest {

    @Test
    fun `every spec has a unique name and a strict object schema`() {
        val names = ChatGptToolCatalog.specs.map { it.name }
        assertEquals(names.size, names.toSet().size)
        ChatGptToolCatalog.specs.forEach { spec ->
            val definition = spec.definition
            assertEquals("function", definition.getString("type"))
            assertEquals(spec.name, definition.getString("name"))
            assertTrue(spec.name, definition.getBoolean("strict"))
            val parameters = definition.getJSONObject("parameters")
            assertEquals(spec.name, "object", parameters.getString("type"))
            assertFalse(spec.name, parameters.getBoolean("additionalProperties"))
            // strict mode requires every property to be listed as required.
            val properties = parameters.getJSONObject("properties").keys().asSequence().toSet()
            val required = parameters.getJSONArray("required")
            val requiredNames = (0 until required.length()).map { required.getString(it) }.toSet()
            assertEquals(spec.name, properties, requiredNames)
        }
    }

    @Test
    fun `system commands are exposed without the ones the model must not drive`() {
        assertTrue("torch_toggle" in ChatGptToolCatalog.SYSTEM_COMMANDS)
        assertFalse("home" in ChatGptToolCatalog.SYSTEM_COMMANDS)
        assertFalse("back" in ChatGptToolCatalog.SYSTEM_COMMANDS)
        assertFalse("power_menu" in ChatGptToolCatalog.SYSTEM_COMMANDS)
        // Deep mode transitions go through set_deep_mode so the session is recorded.
        assertFalse("deep_mode_on" in ChatGptToolCatalog.SYSTEM_COMMANDS)
        assertFalse("deep_mode_off" in ChatGptToolCatalog.SYSTEM_COMMANDS)
    }

    @Test
    fun `outward and destructive actions ask first, reversible ones run with a receipt`() {
        val approvalRequired = setOf(
            "append_log", "manage_subscription", "set_deep_mode",
            "set_alarm", "start_timer", "open_app",
        )
        approvalRequired.forEach { name ->
            val spec = ChatGptToolCatalog.find(name)
            assertNotNull(name, spec)
            assertTrue(name, spec!!.requiresApprovalFor(JSONObject()))
        }
        assertTrue(ChatGptToolCatalog.find("update_task")!!.requiresApprovalFor(JSONObject().put("action", "delete")))
        // Undoable from the receipt, so they run straight away.
        assertFalse(ChatGptToolCatalog.find("update_task")!!.requiresApprovalFor(JSONObject().put("action", "complete")))
        listOf("add_tasks", "mark_habit", "get_screen_time", "list_installed_apps", "get_device_glance", "parse_quick_log").forEach { name ->
            assertFalse(name, ChatGptToolCatalog.find(name)!!.requiresApprovalFor(JSONObject()))
        }
    }

    @Test
    fun `run_system_command asks only for the consequential commands`() {
        val spec = ChatGptToolCatalog.find("run_system_command")!!
        assertTrue(spec.requiresApprovalFor(JSONObject().put("command", "lock")))
        assertTrue(spec.requiresApprovalFor(JSONObject().put("command", "screenshot")))
        assertFalse(spec.requiresApprovalFor(JSONObject().put("command", "torch_toggle")))
        assertFalse(spec.requiresApprovalFor(JSONObject().put("command", "dnd_on")))
        // Unreadable or absent arguments fall back to asking rather than running.
        assertTrue(spec.requiresApprovalFor(null))
        assertTrue(spec.requiresApprovalFor(JSONObject()))
    }
}

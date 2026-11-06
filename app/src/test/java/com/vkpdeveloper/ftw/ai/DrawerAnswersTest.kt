package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.ai.answer.DrawerAnswers
import com.vkpdeveloper.ftw.ai.answer.SettingsPages
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolCatalog
import com.vkpdeveloper.ftw.chatgpt.tools.ToolApprovalPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

class DrawerAnswersTest {
    @Test
    fun `answer row only gets tools that never ask for approval and never write`() {
        val writes = setOf("add_tasks", "update_task", "append_log", "mark_habit", "manage_subscription", "remember_memory", "forget_memory", "set_alarm", "start_timer", "open_app", "set_deep_mode", "run_system_command")
        DrawerAnswers.READ_TOOLS.forEach { name ->
            val spec = assertNotNull(name, ChatGptToolCatalog.find(name)).let { ChatGptToolCatalog.find(name)!! }
            assertEquals(name, ToolApprovalPolicy.AUTOMATIC, spec.approvalPolicy)
            assertFalse(name, name in writes)
        }
    }

    @Test
    fun `cache key ignores case, spacing and end punctuation`() {
        assertEquals(DrawerAnswers.normalize("grams in a cup of rice"), DrawerAnswers.normalize("  Grams in a  cup of rice? "))
    }

    @Test
    fun `settings page ids are unique and match the tool's enum`() {
        val ids = SettingsPages.pages.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val enum = SettingsPages.definition().getJSONObject("parameters").getJSONObject("properties").getJSONObject("id").getJSONArray("enum")
        assertEquals(ids, (0 until enum.length()).map(enum::getString))
        assertEquals("keyboard", SettingsPages.find("keyboard")?.id)
    }
}

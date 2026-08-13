package com.vkpdeveloper.ftw.chatgpt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ChatTitleTest {
    @Test
    fun `title instructions carry the chosen voice`() {
        val deadpan = chatTitleInstructions(
            ChatGptPersona(preset = ChatGptPersonaPreset.DEADPAN),
        )

        assertTrue(deadpan.contains("Dry, flat, and short"))
        assertTrue(deadpan.contains("At most $CHAT_TITLE_MAX_WORDS words"))
    }

    @Test
    fun `custom voice direction reaches the title prompt`() {
        val instructions = chatTitleInstructions(
            ChatGptPersona(
                preset = ChatGptPersonaPreset.CUSTOM,
                customInstructions = "talk like a pirate",
            ),
        )

        assertTrue(instructions.contains("talk like a pirate"))
    }

    @Test
    fun `age shifts the title register`() {
        val instructions = chatTitleInstructions(
            ChatGptPersona(birthYear = 2010),
            nowEpochMs = epochMsForYear(2026),
        )

        assertTrue(instructions.contains("the way they text"))
    }

    @Test
    fun `unknown age leaves the register out`() {
        val instructions = chatTitleInstructions(ChatGptPersona(birthYear = 0))

        assertTrue(!instructions.contains("the way they text"))
    }

    private fun epochMsForYear(year: Int): Long = Calendar.getInstance()
        .apply { set(year, Calendar.JUNE, 1, 12, 0, 0) }
        .timeInMillis

    @Test
    fun `tool usage outranks the opening line in the title prompt`() {
        val instructions = chatTitleInstructions(
            persona = ChatGptPersona(),
            toolHints = toolTitleHints(listOf("get_spend_summary", "list_transactions")),
        )

        assertTrue(instructions.contains("money and spending"))
    }

    @Test
    fun `tool hints collapse related tools and drop unknown ones`() {
        assertEquals(
            "money and spending",
            toolTitleHints(listOf("get_spend_summary", "get_budget_overview")),
        )
        assertEquals("", toolTitleHints(listOf("something_unmapped")))
    }

    @Test
    fun `starters only offer features that are set up`() {
        assertEquals(
            listOf("Where did my money go this month?", "How much am I on my phone?", "What should I focus on today?"),
            chatStarters(hasMoneyLog = true, hasBudget = false, hasHabits = false),
        )
    }

    @Test
    fun `starters always fill up even with nothing configured`() {
        val starters = chatStarters(hasMoneyLog = false, hasBudget = false, hasHabits = false)

        assertEquals(2, starters.size)
        assertTrue(starters.none { it.contains("money") })
    }

    @Test
    fun `title generation uses luna at low reasoning`() {
        assertEquals("gpt-5.6-luna", CHAT_TITLE_MODEL)
        assertEquals("low", CHAT_TITLE_REASONING_EFFORT)
    }

    @Test
    fun `generated title removes model formatting`() {
        assertEquals(
            "Plan the August Product Launch",
            normalizeGeneratedChatTitle("  Title: **Plan the August Product Launch**  \nExtra text"),
        )
    }

    @Test
    fun `generated title is capped at fifteen words`() {
        val title = normalizeGeneratedChatTitle(
            "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen",
        )

        assertEquals(CHAT_TITLE_MAX_WORDS, title?.split(' ')?.size)
        assertEquals(
            "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen",
            title,
        )
    }

    @Test
    fun `blank generated title is rejected`() {
        assertNull(normalizeGeneratedChatTitle("  \n  "))
    }
}

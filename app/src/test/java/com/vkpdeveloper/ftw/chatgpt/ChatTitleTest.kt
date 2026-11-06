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
    fun `starters lead with what is happening today`() {
        val evening = StarterDay(waitingSpends = 2, openItems = 3, hour = 21, screenTimeMs = 4 * 60 * 60_000L)
        assertEquals(
            listOf("Log today's spends", "What's left today?", "Plan tomorrow"),
            chatStarters(hasMoneyLog = true, hasBudget = true, hasHabits = true, today = evening),
        )

        val busyPhone = StarterDay(hour = 10, screenTimeMs = 4 * 60 * 60_000L)
        assertEquals(
            listOf("How much am I on my phone?", "Where did my money go this month?", "What should I focus on today?"),
            chatStarters(hasMoneyLog = true, hasBudget = false, hasHabits = false, today = busyPhone),
        )
    }

    @Test
    fun `starters always fill up even with nothing configured`() {
        val starters = chatStarters(hasMoneyLog = false, hasBudget = false, hasHabits = false)

        assertEquals(2, starters.size)
        assertTrue(starters.none { it.contains("money") })
    }

    @Test
    fun `titles use a small model the account has, else the chat model at its lowest thinking`() {
        val terra = ChatGptModelOption("gpt-5.6-terra", "Terra", listOf("low", "medium"))
        val sol = ChatGptModelOption("gpt-6.1-sol", "Sol", listOf("minimal", "low", "high"))
        val luna = ChatGptModelOption("gpt-6-luna", "Luna", listOf("low", "medium"))

        assertEquals("gpt-6-luna" to "low", titleModel(listOf(terra, sol, luna), "gpt-6.1-sol"))
        assertEquals("gpt-6.1-sol" to "minimal", titleModel(listOf(terra, sol), "gpt-6.1-sol"))
        // Nothing known yet: the chat's model, never a name the account may not have.
        assertEquals("gpt-6.1-sol" to "low", titleModel(emptyList(), "gpt-6.1-sol"))
    }

    @Test
    fun `the first line is the title until a better one arrives`() {
        assertEquals("Plan my week", firstLineTitle("\n  Plan   my week\nwith gym days"))
        assertEquals("Help me write a polite note to my…", firstLineTitle("Help me write a polite note to my landlord about the leak"))
        assertEquals(null, firstLineTitle("   "))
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

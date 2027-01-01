package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.AgentActivityRules.Doing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentActivityRulesTest {
    @Test
    fun `actions become one word`() {
        assertEquals(Doing.TAPPING, AgentActivityRules.act("tap"))
        assertEquals(Doing.TAPPING, AgentActivityRules.act("long_press"))
        assertEquals(Doing.TYPING, AgentActivityRules.act("type"))
        assertEquals(Doing.TYPING, AgentActivityRules.act("key"))
        assertEquals(Doing.SCROLLING, AgentActivityRules.act("scroll"))
        assertEquals(Doing.SWIPING, AgentActivityRules.act("swipe"))
        assertEquals(Doing.OPENING, AgentActivityRules.act("intent"))
        assertEquals(Doing.BACK, AgentActivityRules.act("nav", "back"))
        assertEquals(Doing.HOME, AgentActivityRules.act("nav", "home"))
        assertEquals(Doing.OPENING, AgentActivityRules.act("nav", "notifications"))
        assertNull(AgentActivityRules.act("dance"))
    }

    @Test
    fun `most words fit the chip whole`() {
        // Android 16 shows a chip's text whole up to 7 characters.
        val long = Doing.entries.filter { it.word.length > 7 }.map { it.word }
        assertEquals(listOf("Scrolling"), long)
        assertTrue(AgentActivityRules.WORKING.length <= 7)
    }

    @Test
    fun `lines say where`() {
        assertEquals("Tapping in WhatsApp", Doing.TAPPING.line("WhatsApp"))
        assertEquals("Opening Chrome", Doing.OPENING.line("Chrome"))
        assertEquals("Opening notifications", Doing.OPENING.line("notifications"))
        assertEquals("Reading the screen", Doing.READING.line(null))
        assertEquals("Going back", Doing.BACK.line("Settings"))
        assertEquals("Typing", Doing.TYPING.line(null))
    }

    @Test
    fun `the chip waits on the person first, then says Working between requests`() {
        assertEquals("Needs you", AgentActivityRules.chip(needsYou = true, doing = Doing.TAPPING, busy = true, sinceLastMs = 0))
        assertEquals("Tapping", AgentActivityRules.chip(false, Doing.TAPPING, busy = false, sinceLastMs = 500))
        assertEquals("Working", AgentActivityRules.chip(false, Doing.TAPPING, busy = false, sinceLastMs = AgentActivityRules.IDLE_MS))
        // A long wait on the phone keeps its word.
        assertEquals("Waiting", AgentActivityRules.chip(false, Doing.WAITING, busy = true, sinceLastMs = 20_000))
        assertEquals("Working", AgentActivityRules.chip(false, null, busy = false, sinceLastMs = 0))
    }

    @Test
    fun `a pending look stands only while it comes late enough for the last action`() {
        val due = 1_000 + AgentActivityRules.IDLE_MS + 50
        assertTrue(AgentActivityRules.checkStands(checkAt = due, lastAt = 1_000, now = 3_000))
        // Acted again meanwhile: that look would still find it busy.
        assertFalse(AgentActivityRules.checkStands(checkAt = due, lastAt = 2_000, now = 3_000))
        // Already done, or never set.
        assertFalse(AgentActivityRules.checkStands(checkAt = due, lastAt = 1_000, now = due))
        assertFalse(AgentActivityRules.checkStands(checkAt = 0, lastAt = 0, now = 3_000))
    }

    @Test
    fun `the mark comes from the computer, or a guess from the name`() {
        assertEquals("codex", AgentActivityRules.mark("codex", "My bot"))
        assertEquals("claude", AgentActivityRules.mark(null, "Claude Code"))
        assertEquals("codex", AgentActivityRules.mark("other", "Codex"))
        assertEquals("cursor", AgentActivityRules.mark(null, "Grok Build"))
        assertEquals("windsurf", AgentActivityRules.mark(null, "Devin Desktop"))
        assertEquals("antigravity", AgentActivityRules.mark(null, "Gemini"))
        assertEquals("amp", AgentActivityRules.mark(null, "Amp"))
        // Words inside other words don't count.
        assertNull(AgentActivityRules.mark(null, "Camping helper"))
        assertNull(AgentActivityRules.mark("droid", "Droid"))
        assertNull(AgentActivityRules.mark(null, "T3 Code"))
    }

    @Test
    fun `an agent with no mark shows its first letters`() {
        assertEquals("T3", AgentActivityRules.letters("T3 Code"))
        assertEquals("D", AgentActivityRules.letters("droid"))
        assertEquals("C", AgentActivityRules.letters("Crush"))
        assertNull(AgentActivityRules.letters(AgentRules.name(null)))
        assertNull(AgentActivityRules.letters("  "))
    }

    @Test
    fun `recent lines keep the newest four, without repeats`() {
        val recent = ArrayDeque<String>()
        listOf("Opening Chrome", "Tapping in Chrome", "Typing in Chrome", "Tapping in Chrome", "Reading Chrome", "Scrolling in Chrome")
            .forEach { AgentActivityRules.remember(recent, it) }
        assertEquals(listOf("Scrolling in Chrome", "Reading Chrome", "Tapping in Chrome", "Typing in Chrome"), recent.toList())
    }
}

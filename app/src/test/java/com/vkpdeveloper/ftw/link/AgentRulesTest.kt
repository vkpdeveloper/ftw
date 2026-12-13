package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRulesTest {
    @Test
    fun `an agent's name is cleaned and capped`() {
        assertEquals("Claude Code", AgentRules.name("  Claude \n Code "))
        // Direction overrides and control characters can't disguise a name.
        assertEquals("Codex", AgentRules.name("‮Co\u0000dex​"))
        assertEquals("An AI agent", AgentRules.name("   "))
        assertEquals("An AI agent", AgentRules.name(null))
        val long = AgentRules.name("A".repeat(80))
        assertEquals(AgentRules.MAX_NAME, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test
    fun `a cut never splits an emoji`() {
        val text = "a".repeat(38) + "😀" + "bbb"
        val cut = AgentRules.cap(text, 40)
        assertFalse(Character.isHighSurrogate(cut[cut.length - 2]))
        assertTrue(cut.endsWith("…"))
    }

    @Test
    fun `screen text is trimmed, collapsed and capped`() {
        assertEquals("Hello there", AgentRules.clean("  Hello \n there "))
        assertNull(AgentRules.clean(" \n "))
        assertNull(AgentRules.clean(null))
        assertEquals(AgentRules.MAX_TEXT, AgentRules.clean("x".repeat(500))!!.length)
    }

    @Test
    fun `names join the way a sentence does`() {
        assertEquals("Claude Code", AgentRules.join(listOf("Claude Code")))
        assertEquals("Claude Code and Codex", AgentRules.join(listOf("Claude Code", "Codex")))
        assertEquals("A, B and C", AgentRules.join(listOf("A", "B", "C")))
    }

    @Test
    fun `sending, posting and paying words count as whole words`() {
        listOf("Send", "send message", "Post", "Publish now", "Tweet", "Pay ₹500", "Pay now", "Buy now", "Purchase",
            "Place order", "Order", "Checkout", "Check out", "Transfer", "Donate", "Subscribe", "SEND").forEach {
            assertTrue(it, AgentRules.sensitiveWord(it) != null)
        }
        listOf("Sending…", "Resend code", "Posts", "Payment history", "Orders", "Subscribed", "Settings", "Repost").forEach {
            assertNull(it, AgentRules.sensitiveWord(it))
        }
        assertEquals("Place  order", AgentRules.sensitiveWord("Place  order now"))
    }

    @Test
    fun `ids that send, post or pay count anywhere in the id`() {
        assertTrue(AgentRules.sensitiveId("send_button"))
        assertTrue(AgentRules.sensitiveId("btnPayNow"))
        assertTrue(AgentRules.sensitiveId("checkout_cta"))
        assertTrue(AgentRules.sensitiveId("fab_post"))
        assertFalse(AgentRules.sensitiveId("search_src_text"))
        assertFalse(AgentRules.sensitiveId(null))
    }

    @Test
    fun `a press needs an OK for a sensitive word or id`() {
        assertTrue(AgentRules.needsOk(listOf("Send"), emptyList()))
        assertTrue(AgentRules.needsOk(emptyList(), listOf("send")))
        assertFalse(AgentRules.needsOk(listOf("Mom", "9:41"), listOf("row")))
    }

    @Test
    fun `search and address fields take Enter without an OK`() {
        assertTrue(AgentRules.isSearchField("search_src_text", null, "EditText", null, false))
        assertTrue(AgentRules.isSearchField("url_bar", null, "EditText", null, false))
        assertTrue(AgentRules.isSearchField(null, "Search or type web address", "EditText", null, false))
        assertTrue(AgentRules.isSearchField(null, null, "EditText", "Find in page", false))
        assertTrue(AgentRules.isSearchField(null, null, "EditText", null, inSearchView = true))
        assertTrue(AgentRules.isSearchField("query", null, "EditText", null, false))
        assertFalse(AgentRules.isSearchField("entry", "Message", "EditText", null, false))
        assertFalse(AgentRules.isSearchField(null, null, "EditText", null, false))
    }

    @Test
    fun `questions read as plain sentences`() {
        assertEquals("Claude Code wants to tap “Send”", AgentRules.pressTitle("Claude Code", long = false, label = "Send"))
        assertEquals("Codex wants to long press here", AgentRules.pressTitle("Codex", long = true, label = null))
        assertEquals("Claude Code wants to press Enter", AgentRules.enterTitle("Claude Code"))
        assertEquals("Claude Code wants to send a text to Sam", AgentRules.askTitle("Claude Code", "Send a text to Sam."))
        assertEquals("Claude Code wants to SMS Sam", AgentRules.askTitle("Claude Code", "SMS Sam"))
        assertEquals("Claude Code wants your OK", AgentRules.askTitle("Claude Code", " "))
        assertEquals("in Messages: “see you at 3”", AgentRules.where("Messages", " see you\nat 3 "))
        assertEquals("in Messages", AgentRules.where("Messages", null))
        assertEquals("Let Codex use your phone again?", AgentRules.againTitle("Codex"))
    }

    @Test
    fun `the session notification names every agent`() {
        assertEquals("Claude Code is using your phone", AgentRules.sessionTitle(listOf("Claude Code")))
        assertEquals("Claude Code and Codex are using your phone", AgentRules.sessionTitle(listOf("Claude Code", "Codex")))
        assertEquals("From Work laptop. Sending, posting and paying wait for your OK.", AgentRules.sessionText("Work laptop"))
        assertEquals("From your computer. Sending, posting and paying wait for your OK.", AgentRules.sessionText(" "))
    }
}

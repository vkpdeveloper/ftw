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
    fun `in Auto, sending and posting just happen`() {
        listOf("Send", "Post", "Publish", "Tweet", "Reply", "Share").forEach {
            assertNull(it, AgentRules.pressStep("com.whatsapp", listOf(it), listOf("send")))
        }
        assertNull(AgentRules.pressStep("com.android.chrome", listOf("Mom", "9:41"), listOf("row")))
    }

    @Test
    fun `paying and buying are the person's, as whole words`() {
        listOf("Pay ₹500", "Pay now", "Buy now", "Purchase", "Place order", "Checkout", "Check out", "Donate", "PAY").forEach {
            assertEquals(it, AgentRules.Step.MONEY, AgentRules.pressStep("com.shop", listOf(it), emptyList()))
        }
        listOf("Payment history", "Orders", "Subscribe", "Sort order", "Repay", "Transfer files").forEach {
            assertNull(it, AgentRules.pressStep("com.shop", listOf(it), emptyList()))
        }
        assertEquals(AgentRules.Step.MONEY, AgentRules.pressStep("com.shop", emptyList(), listOf("btn_pay")))
        assertEquals("Place  order", AgentRules.moneyWord("Place  order now"))
    }

    @Test
    fun `installs, installers and permission prompts are the person's`() {
        assertEquals(AgentRules.Step.INSTALL, AgentRules.pressStep("com.android.vending", listOf("Install"), emptyList()))
        assertEquals(AgentRules.Step.INSTALL, AgentRules.pressStep("com.android.vending", listOf("Uninstall"), emptyList()))
        assertNull(AgentRules.pressStep("com.android.vending", listOf("Installed"), emptyList()))
        assertEquals(AgentRules.Step.INSTALL, AgentRules.pressStep("com.google.android.packageinstaller", listOf("Cancel"), emptyList()))
        assertEquals(AgentRules.Step.SECURITY, AgentRules.pressStep("com.google.android.permissioncontroller", listOf("Allow"), emptyList()))
    }

    @Test
    fun `security settings are the person's, other settings are not`() {
        listOf("Screen lock", "Fingerprint", "Accessibility", "Accounts", "Factory reset", "Developer options", "App permissions").forEach {
            assertEquals(it, AgentRules.Step.SECURITY, AgentRules.pressStep("com.android.settings", listOf(it), emptyList()))
        }
        listOf("Wi-Fi", "Display", "Battery", "Sound").forEach {
            assertNull(it, AgentRules.pressStep("com.android.settings", listOf(it), emptyList()))
        }
        assertNull(AgentRules.pressStep("com.whatsapp", listOf("Account"), emptyList()))
    }

    @Test
    fun `card numbers are found by their check digit`() {
        assertTrue(AgentRules.hasCardNumber("4111 1111 1111 1111"))
        assertTrue(AgentRules.hasCardNumber("my card is 5555-5555-5555-4444 ok"))
        assertTrue(AgentRules.hasCardNumber("4012888888881881"))
        assertFalse(AgentRules.hasCardNumber("4111 1111 1111 1112"))
        assertFalse(AgentRules.hasCardNumber("Call me on +91 98765 43210"))
        assertFalse(AgentRules.hasCardNumber("0000000000000000"))
        assertFalse(AgentRules.hasCardNumber("Hi from Codex"))
        assertFalse(AgentRules.hasCardNumber(null))
    }

    @Test
    fun `card, CVV and PIN fields are secret`() {
        assertTrue(AgentRules.isSecretField("card_number", null, null))
        assertTrue(AgentRules.isSecretField(null, "CVV", null))
        assertTrue(AgentRules.isSecretField(null, "MM/YY", null))
        assertTrue(AgentRules.isSecretField(null, "Enter UPI PIN", null))
        assertTrue(AgentRules.isSecretField(null, null, "Security code"))
        assertFalse(AgentRules.isSecretField("entry", "Message", null))
        assertFalse(AgentRules.isSecretField(null, "Pinned chats", null))
        assertFalse(AgentRules.isSecretField(null, null, null))
    }

    @Test
    fun `sends are counted, searches and rows are not`() {
        assertTrue(AgentRules.isSend(listOf("Send"), emptyList()))
        assertTrue(AgentRules.isSend(emptyList(), listOf("send_button")))
        assertFalse(AgentRules.isSend(listOf("Sending…", "Resend code"), listOf("row")))
    }

    @Test
    fun `search and address fields are not sends`() {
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
        assertEquals("Claude Code has sent 20 messages in a minute", AgentRules.burstTitle("Claude Code"))
        assertEquals("Codex needs you on the phone", AgentRules.stepTitle("Codex"))
        assertEquals(
            "App installs and removals stay with you. Do “Install” in Play Store yourself. Your agent waits and goes on once it's done; tap Done if it doesn't notice.",
            AgentRules.stepText(AgentRules.Step.INSTALL, "Play Store", "Install"),
        )
        assertEquals("Claude Code wants to send a text to Sam", AgentRules.askTitle("Claude Code", "Send a text to Sam."))
        assertEquals("Claude Code wants to SMS Sam", AgentRules.askTitle("Claude Code", "SMS Sam"))
        assertEquals("Claude Code wants your OK", AgentRules.askTitle("Claude Code", " "))
        assertEquals("in Messages: “see you at 3”", AgentRules.where("Messages", " see you\nat 3 "))
        assertEquals("in Messages", AgentRules.where("Messages", null))
    }

    @Test
    fun `after Stop, only the next moment hears it, then calls start without asking`() {
        assertFalse(AgentRules.stopNotice(null, 1_000_000L))
        assertTrue(AgentRules.stopNotice(1_000_000L, 1_000_000L))
        assertTrue(AgentRules.stopNotice(1_000_000L, 1_000_000L + AgentRules.STOP_NOTICE_MS - 1))
        assertFalse(AgentRules.stopNotice(1_000_000L, 1_000_000L + AgentRules.STOP_NOTICE_MS))
        assertFalse(AgentRules.stopNotice(1_000_000L, 999_000L))
    }

    @Test
    fun `the session notification names every agent`() {
        assertEquals("Claude Code is using your phone", AgentRules.sessionTitle(listOf("Claude Code")))
        assertEquals("Claude Code and Codex are using your phone", AgentRules.sessionTitle(listOf("Claude Code", "Codex")))
        assertEquals("From Work laptop. Installs, payments, card numbers and security settings stay with you.", AgentRules.sessionText("Work laptop"))
        assertEquals("From your computer. Installs, payments, card numbers and security settings stay with you.", AgentRules.sessionText(" "))
    }

    @Test
    fun `a Stop right after a call begins still counts for that call`() {
        // Began with no Stop yet (count 0); Stop pressed before the call recorded anything else (count 1).
        assertTrue(AgentRules.stoppedSince(0L, 1L))
        // A call that began after that Stop isn't in it.
        assertFalse(AgentRules.stoppedSince(1L, 1L))
        assertTrue(AgentRules.stoppedSince(1L, 2L))
    }
}

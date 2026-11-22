package com.vkpdeveloper.ftw.actions

import com.vkpdeveloper.ftw.assistant.VoiceMatcher
import com.vkpdeveloper.ftw.data.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionMatchTest {
    private val whatsApp = AppOption("com.whatsapp", "WhatsApp", listOf("WhatsApp", "wa"))
    private val telegram = AppOption("org.telegram.messenger", "Telegram")
    private val gpay = AppOption("com.google.android.apps.nbu.paisa.user", "Google Pay")
    private val phonePe = AppOption("com.phonepe.app", "PhonePe")

    @Test
    fun `one capable app opens without a question`() {
        assertEquals(AppPick.One(gpay), AppPicker.pick(listOf(gpay, gpay.copy()), null))
    }

    @Test
    fun `several apps are offered by name, most used first`() {
        val pick = AppPicker.pick(listOf(gpay, phonePe), null) { if (it == phonePe) 9 else 1 }
        assertEquals(AppPick.Several(listOf(phonePe, gpay)), pick)
    }

    @Test
    fun `a named app is used as named, including what people call it out loud`() {
        assertEquals(AppPick.One(telegram), AppPicker.pick(listOf(whatsApp, telegram), "telegram"))
        assertEquals(AppPick.One(gpay), AppPicker.pick(listOf(gpay, phonePe), "gpay"))
        assertEquals(AppPick.One(whatsApp), AppPicker.pick(listOf(whatsApp, telegram), "wa"))
    }

    @Test
    fun `a named app that cannot do it is never swapped for another`() {
        assertEquals(AppPick.NotFound("Paytm"), AppPicker.pick(listOf(gpay, phonePe), "Paytm"))
        assertEquals(AppPick.None, AppPicker.pick(emptyList(), "Paytm"))
    }

    @Test
    fun `contacts below the floor are never offered`() {
        val contacts = listOf(contact("Ana Lopez"), contact("Anand Rao"), contact("Alex Kim"))
        assertTrue(ContactMatch.shortlist(contacts, "mom").isEmpty())
        assertEquals("Ana Lopez", VoiceMatcher.confident(ContactMatch.shortlist(contacts, "Ana"))?.name)
    }

    @Test
    fun `two contacts with the same name are asked about, not guessed`() {
        val shortlist = ContactMatch.shortlist(listOf(contact("Ana", "111"), contact("Ana", "222")), "ana")
        assertEquals(2, shortlist.size)
        assertNull(VoiceMatcher.confident(shortlist))
    }

    @Test
    fun `shortcut labels match what they do`() {
        assertEquals(100, ShortcutMatch.score("new event", "New event"))
        assertTrue(ShortcutMatch.score("scan document", "Scan document") > ShortcutMatch.score("scan document", "Scan QR code"))
        assertTrue(ShortcutMatch.score("add a checklist", "New list") > 0)
        assertEquals(0, ShortcutMatch.score("compose", "New event"))
    }

    @Test
    fun `screen pulls save at once only when the screen shows them`() {
        val screen = "Dentist appointment on 12 Nov at 4:30 PM, City Dental\nPaid Rs 1,250.00 to Third Wave Coffee"
        assertTrue(ScreenPull.onScreen("Dentist appointment, City Dental", screen))
        assertFalse(ScreenPull.onScreen("Buy milk on the way home", screen))
        assertTrue(ScreenPull.amountOnScreen(1250.0, screen))
        assertFalse(ScreenPull.amountOnScreen(125.0, screen))
    }

    private fun contact(name: String, number: String = "98765 43210") = SearchResult.Contact(name, number, null)
}

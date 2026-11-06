package com.vkpdeveloper.ftw.actions

import android.app.Application
import android.content.Intent
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryEntry
import com.vkpdeveloper.ftw.data.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ActionsParsingTest {

    @Test
    fun typedRequestsParseIntoTheRightAction() {
        assertEquals(DrawerActionGrammar.Request.Navigate("office"), DrawerActionGrammar.parse("navigate to office"))
        assertEquals(DrawerActionGrammar.Request.Ride("the airport"), DrawerActionGrammar.parse("Book a cab to the airport"))
        assertEquals(
            DrawerActionGrammar.Request.Message("ana", "running late", null),
            DrawerActionGrammar.parse("text ana that running late"),
        )
        assertEquals(
            DrawerActionGrammar.Request.Message("Ana", "on my way", AppIntents.MessageChannel.WHATSAPP),
            DrawerActionGrammar.parse("wa Ana on my way"),
        )
        assertEquals(DrawerActionGrammar.Request.Play("lo-fi beats", "spotify"), DrawerActionGrammar.parse("play lo-fi beats on spotify"))
        assertEquals(DrawerActionGrammar.Request.Play("arijit singh", null), DrawerActionGrammar.parse("play arijit singh"))
    }

    @Test
    fun ordinarySearchesAreNotActions() {
        listOf("whatsapp", "text", "maps", "message ana", "playstore", "navigate").forEach {
            assertNull(it, DrawerActionGrammar.parse(it))
        }
    }

    @Test
    fun messageIntentsPrefillButNeverSend() {
        val wa = AppIntents.message(AppIntents.MessageChannel.WHATSAPP, "+91 98450 12345", "Running late, sorry!")!!
        assertEquals(Intent.ACTION_VIEW, wa.action)
        assertEquals("https://wa.me/919845012345?text=Running%20late%2C%20sorry!", wa.dataString)
        assertEquals(AppIntents.WHATSAPP, wa.`package`)

        val sms = AppIntents.message(AppIntents.MessageChannel.SMS, "98450 12345", "hi")!!
        assertEquals(Intent.ACTION_SENDTO, sms.action)
        assertEquals("smsto:9845012345", sms.dataString)
        assertEquals("hi", sms.getStringExtra("sms_body"))

        assertNull(AppIntents.message(AppIntents.MessageChannel.WHATSAPP, "123", "hi"))
    }

    @Test
    fun onlyWebLinksAndRealUpiIdsOpen() {
        assertNull(AppIntents.openUrl("intent://scan#Intent;end"))
        assertNull(AppIntents.openUrl("file:///sdcard/a"))
        assertEquals("https://example.com/a", AppIntents.openUrl(" https://example.com/a ")!!.dataString)

        assertNull(AppIntents.upi("not a vpa", null, 10.0, null))
        val upi = AppIntents.upi("ana@okaxis", "Ana", 250.0, "dinner")!!
        assertEquals("upi://pay?pa=ana%40okaxis&pn=Ana&am=250.00&tn=dinner&cu=INR", upi.dataString)
    }

    @Test
    fun rideOpensWithTheDropSet() {
        val uber = AppIntents.ride(AppIntents.UBER, "Kempegowda Airport T1", 13.19, 77.7)!!
        assertEquals(AppIntents.UBER, uber.`package`)
        assertTrue(uber.dataString!!.contains("dropoff[formatted_address]=Kempegowda%20Airport%20T1"))
        assertTrue(uber.dataString!!.contains("dropoff[latitude]=13.19"))
        // Ola needs coordinates for the drop; without them it opens on pickup.
        assertEquals("olacabs://app/launch", AppIntents.ride(AppIntents.OLA, "Airport", null, null)!!.dataString)
    }

    @Test
    fun savedPlacesComeFromAddressMemories() {
        val entries = listOf(
            MemoryEntry("work_hours", "When do you work?", "9 to 6", 1),
            MemoryEntry("office_address", "Where is your office?", "Embassy Tech Village", 2),
            MemoryEntry("home_location", "Where do you live?", "HSR Layout", 3),
        )
        assertEquals("Embassy Tech Village", SavedPlaces.pick(entries, "work"))
        assertEquals("HSR Layout", SavedPlaces.pick(entries, "home"))
        assertEquals("work", SavedPlaces.kindOf("my office"))
        assertNull(SavedPlaces.kindOf("airport"))
    }

    @Test
    fun contactMustBeAClearMatch() {
        val ana = SearchResult.Contact("Ana Fernandes", "+919845012345", null)
        val anand = SearchResult.Contact("Anand Rao", "+919845000000", null)
        val bob = SearchResult.Contact("Bob", "+919800000000", null)
        assertEquals(ana, DrawerActions.bestContact("ana", listOf(ana, bob)))
        assertNull(DrawerActions.bestContact("zed", listOf(ana, bob)))
        val twin = SearchResult.Contact("Ana Silva", "+919811111111", null)
        assertNull(DrawerActions.bestContact("ana", listOf(ana, twin, anand)))
    }

    @Test
    fun shortcutMatchPrefersTheWholeLabel() {
        assertEquals(100, ShortcutMatch.score("New list", "New list"))
        assertTrue(ShortcutMatch.score("start a new checklist", "New list") > 0)
        assertTrue(ShortcutMatch.score("chat with mom", "Mom") > 0)
        assertEquals(0, ShortcutMatch.score("scan a document", "New list"))
    }
}

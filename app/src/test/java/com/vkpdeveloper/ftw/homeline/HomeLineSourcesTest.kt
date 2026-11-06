package com.vkpdeveloper.ftw.homeline

import android.app.Application
import android.app.Notification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HomeLineSourcesTest {
    private val minute = 60_000L
    private val now = 1_800_000_000_000L

    private fun event(inMin: Int, title: String = "Standup", location: String? = null, description: String? = null) =
        CalEvent(7, title, now + inMin * minute, now + (inMin + 30) * minute, location, description)

    @Test
    fun `next event line only within the hour, meeting link first`() {
        assertNull(EventRules.item(listOf(event(90)), now))
        val soon = EventRules.item(listOf(event(40), event(12, "Dentist", location = "Smile Clinic")), now)!!
        assertEquals("Dentist in 12 min, Smile Clinic", soon.text)
        assertEquals(75, soon.priority)
        assertTrue((soon.tap as HomeLineTap.Uri).uri.startsWith("geo:0,0?q=Smile"))

        val call = EventRules.item(listOf(event(-3, description = "Join: https://meet.google.com/abc-defg-hij.")), now)!!
        assertEquals("Standup now", call.text)
        assertEquals(HomeLineTap.Uri("https://meet.google.com/abc-defg-hij"), call.tap)
    }

    private fun note(pkg: String, title: String, text: String = "", ongoing: Boolean = false, category: String? = null) =
        LiveNote("k", pkg, title, text, now, ongoing, category)

    @Test
    fun `orders and rides show while live and go when done`() {
        val swiggy = note("in.swiggy.android", "Out for delivery", "Arriving in 12 mins")
        assertTrue(LiveRules.isLive(swiggy))
        assertEquals("Swiggy: Out for delivery, Arriving in 12 mins", LiveRules.orderItem(swiggy).text)
        assertFalse(LiveRules.isLive(note("in.swiggy.android", "Order delivered", "Enjoy your meal")))
        assertFalse("offers are not orders", LiveRules.isLive(note("in.swiggy.android", "50% off tonight")))
        assertFalse("unknown app", LiveRules.isLive(note("com.example", "Driver arriving")))
        assertTrue(LiveRules.isLive(note("com.ubercab", "Your ride", ongoing = true)))
    }

    @Test
    fun `missed calls name the caller and offer a drafted text with a number`() {
        val byNumber = note("com.google.android.dialer", "Missed call", "+91 98765 43210", category = Notification.CATEGORY_MISSED_CALL)
        assertTrue(LiveRules.isMissedCall(byNumber))
        assertEquals("+91 98765 43210", LiveRules.caller(byNumber))
        assertEquals("+919876543210", LiveRules.number(LiveRules.caller(byNumber)))
        val item = LiveRules.callItem(byNumber, "+919876543210", LiveRules.reply(null))
        assertEquals(HomeLineTap.Uri("tel:+919876543210"), item.tap)
        assertEquals("Text: Can't talk now, will call you back soon.", item.more.single().label)

        val named = note("com.google.android.dialer", "Missed call from Ana")
        assertTrue(LiveRules.isMissedCall(named))
        assertEquals("Ana", LiveRules.caller(named))
        assertNull(LiveRules.number("Ana"))
        assertTrue(LiveRules.callItem(named, null, "x").more.isEmpty())
        assertFalse(LiveRules.isMissedCall(note("com.google.android.dialer", "Ongoing call")))
    }
}

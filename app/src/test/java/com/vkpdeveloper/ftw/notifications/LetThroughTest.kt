package com.vkpdeveloper.ftw.notifications

import android.app.Notification
import com.vkpdeveloper.ftw.actions.ActionsConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LetThroughTest {
    private val config = ActionsConfig(letImportantThrough = true, alwaysLetThrough = listOf("Amma", "door, urgent"))

    @Test
    fun theListDeliveriesAndCallsGetThroughChatterDoesNot() {
        assertEquals("your list", LetThrough.reason(config, "wa", "Amma", "Amma", "Call when free", null))
        assertEquals("your list", LetThrough.reason(config, "slack", "#ops", "Arun", "URGENT: build is red", null))
        assertEquals("a delivery or ride", LetThrough.reason(config, "swiggy", "Swiggy", "", "Delivery partner Ravi is waiting at the gate.", null))
        assertEquals("a call", LetThrough.reason(config, "dialer", "Unknown", "", "Incoming call", Notification.CATEGORY_CALL))
        assertEquals("a bank alert", LetThrough.reason(config, "bank", "HDFC Bank", "", "Suspicious transaction on your card. Not you?", null))
        assertNull(LetThrough.reason(config, "wa", "Office cricket", "Sunil", "who has the stumps?", null))
        // A word inside another word is not a match.
        assertNull(LetThrough.reason(config, "shop", "Store", "", "Doorbuster deals", null))
    }

    @Test
    fun notImportantWinsOverEveryRule() {
        val muted = config.copy(neverLetThrough = listOf("swiggy|Swiggy"))
        assertNull(LetThrough.reason(muted, "swiggy", "Swiggy", "", "Your order is at the door", null))
    }
}

package com.vkpdeveloper.ftw.hiddenapps

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenAppOpenGateTest {
    @Test
    fun `app name requires exact case and spacing`() {
        assertTrue(HiddenAppOpenGate.nameMatches("Instagram", "Instagram"))
        assertFalse(HiddenAppOpenGate.nameMatches("instagram", "Instagram"))
        assertFalse(HiddenAppOpenGate.nameMatches("Instagram ", "Instagram"))
        assertFalse(HiddenAppOpenGate.nameMatches("Insta gram", "Instagram"))
    }

    @Test
    fun `reason requires ten words and fifteen characters`() {
        assertTrue(
            HiddenAppOpenGate.reasonIsLongEnough(
                "I need to post a photo for my family today"
            )
        )
        assertFalse(HiddenAppOpenGate.reasonIsLongEnough("This sentence is long enough"))
        assertFalse(HiddenAppOpenGate.reasonIsLongEnough("a b c d e f g h i"))
    }

    @Test
    fun `open gate requires both answers`() {
        val reason = "I need to post a photo for my family today"

        assertTrue(HiddenAppOpenGate.canOpen("Instagram", "Instagram", reason))
        assertFalse(HiddenAppOpenGate.canOpen("Instagram", "instagram", reason))
        assertFalse(HiddenAppOpenGate.canOpen("Instagram", "Instagram", "Just checking"))
    }
}

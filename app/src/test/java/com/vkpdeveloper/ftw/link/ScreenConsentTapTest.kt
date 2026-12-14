package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenConsentTapTest {
    @Test
    fun `the start buttons count`() {
        assertTrue(ScreenConsentTap.isStartText("Share screen"))
        assertTrue(ScreenConsentTap.isStartText(" Start now "))
        assertTrue(ScreenConsentTap.isStartText("SHARE"))
    }

    @Test
    fun `the choice of what to share and cancel never count`() {
        assertFalse(ScreenConsentTap.isStartText("Share entire screen"))
        assertFalse(ScreenConsentTap.isStartText("Share one app"))
        assertFalse(ScreenConsentTap.isStartText("Cancel"))
        assertFalse(ScreenConsentTap.isStartText("Share your screen with CalmOS?"))
    }
}

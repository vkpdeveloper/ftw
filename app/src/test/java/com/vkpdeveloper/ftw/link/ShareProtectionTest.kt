package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareProtectionTest {
    private val android15 = 35
    private val android16 = 36

    @Test
    fun `below Android 15 there is no protection to tell`() {
        for (sdk in listOf(24, 29, 33, 34)) {
            assertNull(ShareProtection.state(sdk, "0"))
            assertNull(ShareProtection.state(sdk, "1"))
            assertNull(ShareProtection.state(sdk, null, failed = true))
        }
    }

    @Test
    fun `0 leaves the protection on and any other number turns it off`() {
        for (sdk in listOf(android15, android16)) {
            assertEquals(ShareProtection.ON, ShareProtection.state(sdk, "0"))
            assertEquals(ShareProtection.OFF, ShareProtection.state(sdk, "1"))
            assertEquals(ShareProtection.OFF, ShareProtection.state(sdk, " 1 "))
            assertEquals(ShareProtection.OFF, ShareProtection.state(sdk, "2"))
        }
    }

    @Test
    fun `a read that failed or found nothing is unknown`() {
        assertEquals(ShareProtection.UNKNOWN, ShareProtection.state(android15, null))
        assertEquals(ShareProtection.UNKNOWN, ShareProtection.state(android15, null, failed = true))
        // A value read before a failure is not trusted either.
        assertEquals(ShareProtection.UNKNOWN, ShareProtection.state(android15, "1", failed = true))
        assertEquals(ShareProtection.UNKNOWN, ShareProtection.state(android15, ""))
        assertEquals(ShareProtection.UNKNOWN, ShareProtection.state(android15, "true"))
    }

    @Test
    fun `the setting is the one AOSP names`() {
        assertEquals("disable_screen_share_protections_for_apps_and_notifications", ShareProtection.SETTING)
        assertEquals("mirror.protection", ShareProtection.FEATURE)
        assertEquals("protection", ShareProtection.FIELD)
    }
}

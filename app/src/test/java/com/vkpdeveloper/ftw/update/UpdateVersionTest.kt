package com.vkpdeveloper.ftw.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateVersionTest {
    @Test
    fun `parses release versions with or without v`() {
        assertEquals(listOf(0, 0, 85), UpdateVersion.parse("0.0.85"))
        assertEquals(listOf(1, 2, 3), UpdateVersion.parse("v1.2.3"))
        assertEquals(listOf(1, 2, 3), UpdateVersion.parse("1.2.3-beta.1"))
    }

    @Test
    fun `development and junk are not versions`() {
        assertNull(UpdateVersion.parse("development"))
        assertNull(UpdateVersion.parse(""))
        assertNull(UpdateVersion.parse(null))
        assertNull(UpdateVersion.parse("1..2"))
        assertNull(UpdateVersion.parse("1.x.2"))
    }

    @Test
    fun `compares numerically, not as text`() {
        assertTrue(UpdateVersion.isNewer("0.0.10", "0.0.9"))
        assertTrue(UpdateVersion.isNewer("0.1.0", "0.0.99"))
        assertTrue(UpdateVersion.isNewer("1.0.0", "0.99.99"))
        assertFalse(UpdateVersion.isNewer("0.0.85", "0.0.85"))
        assertFalse(UpdateVersion.isNewer("0.0.84", "0.0.85"))
        assertEquals(0, UpdateVersion.compare("1.2", "1.2.0"))
        assertTrue(UpdateVersion.isNewer("1.2.1", "1.2"))
    }

    @Test
    fun `nothing is newer than a build that isn't a release`() {
        assertFalse(UpdateVersion.isNewer("0.0.86", "development"))
        assertNull(UpdateVersion.compare("0.0.86", "development"))
    }

    @Test
    fun `only release builds update themselves`() {
        assertTrue(UpdatePolicy.selfUpdating("0.0.85", debug = false))
        assertFalse(UpdatePolicy.selfUpdating("0.0.85", debug = true))
        assertFalse(UpdatePolicy.selfUpdating("development", debug = false))
    }

    @Test
    fun `app start checks at most every few hours`() {
        val now = 1_000_000_000L
        assertTrue(UpdatePolicy.startCheckDue(0L, now))
        assertFalse(UpdatePolicy.startCheckDue(now - 60_000L, now))
        assertTrue(UpdatePolicy.startCheckDue(now - UpdatePolicy.START_CHECK_INTERVAL_MS, now))
        // A clock that went back checks again rather than waiting.
        assertTrue(UpdatePolicy.startCheckDue(now + 60_000L, now))
    }

    @Test
    fun `automatic downloads wait for an unmetered network`() {
        assertTrue(UpdatePolicy.mayDownload(manual = true, metered = true))
        assertTrue(UpdatePolicy.mayDownload(manual = false, metered = false))
        assertFalse(UpdatePolicy.mayDownload(manual = false, metered = true))
    }

    @Test
    fun `background checks run every few hours, and home checks at most hourly`() {
        assertTrue(UpdatePolicy.PERIODIC_HOURS in 1L..6L)
        val now = 1_000_000_000L
        assertFalse(UpdatePolicy.startCheckDue(now - 30 * 60_000L, now))
        assertTrue(UpdatePolicy.startCheckDue(now - 60 * 60_000L, now))
    }

    @Test
    fun `a downloaded version is told once as ready`() {
        assertEquals(UpdateNotice.READY, UpdateNotices.next("0.0.141", null, notifiedReady = "", notifiedAvailable = ""))
        assertNull(UpdateNotices.next("0.0.141", null, notifiedReady = "0.0.141", notifiedAvailable = ""))
    }

    @Test
    fun `a version waiting for Wi-Fi is told once as out`() {
        assertEquals(UpdateNotice.AVAILABLE, UpdateNotices.next(null, "0.0.141", notifiedReady = "", notifiedAvailable = ""))
        assertNull(UpdateNotices.next(null, "0.0.141", notifiedReady = "", notifiedAvailable = "0.0.141"))
        // A newer release is news again.
        assertEquals(UpdateNotice.AVAILABLE, UpdateNotices.next(null, "0.0.142", notifiedReady = "", notifiedAvailable = "0.0.141"))
    }

    @Test
    fun `out first, then ready once it downloads, never out after ready`() {
        assertEquals(UpdateNotice.READY, UpdateNotices.next("0.0.141", null, notifiedReady = "", notifiedAvailable = "0.0.141"))
        assertNull(UpdateNotices.next(null, "0.0.141", notifiedReady = "0.0.141", notifiedAvailable = ""))
    }

    @Test
    fun `nothing new, nothing told`() {
        assertNull(UpdateNotices.next(null, null, notifiedReady = "", notifiedAvailable = ""))
    }
}

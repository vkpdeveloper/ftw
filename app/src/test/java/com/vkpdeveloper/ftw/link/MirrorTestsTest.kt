package com.vkpdeveloper.ftw.link

import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorTestsTest {
    @Test
    fun `every test switch is off unless the computer asks`() {
        val off = MirrorTests.Switches()
        assertFalse(off.frameRate60)
        assertFalse(off.threadBoost)
        assertFalse(off.thermal)
    }

    @Test
    fun `the encoder is told 60 frames a second only with the switch on and the tuned settings`() {
        assertEquals(30, MirrorTests.frameRate(on = false, tuned = true, maxFps = 60))
        assertEquals(60, MirrorTests.frameRate(on = true, tuned = true, maxFps = 60))
        assertEquals(30, MirrorTests.frameRate(on = true, tuned = false, maxFps = 60))
        // A hot phone's frame rate cap wins.
        assertEquals(30, MirrorTests.frameRate(on = true, tuned = true, maxFps = 30))
    }

    @Test
    fun `a cool phone keeps the share as asked`() {
        for (status in listOf(PowerManager.THERMAL_STATUS_NONE, PowerManager.THERMAL_STATUS_LIGHT)) {
            val caps = MirrorTests.caps(status)
            assertEquals(MirrorTests.COOL, caps)
            assertEquals(8_000_000, caps.rate(8_000_000))
            assertEquals(1280, caps.size(1280))
            assertNull(caps.maxFps)
        }
    }

    @Test
    fun `a moderately hot phone lowers only the bit rate ceiling`() {
        val caps = MirrorTests.caps(PowerManager.THERMAL_STATUS_MODERATE)
        assertEquals(4_800_000, caps.rate(8_000_000))
        assertEquals(1280, caps.size(1280))
        assertNull(caps.maxFps)
    }

    @Test
    fun `a severely hot phone also caps size and frame rate`() {
        for (status in listOf(PowerManager.THERMAL_STATUS_SEVERE, PowerManager.THERMAL_STATUS_CRITICAL, PowerManager.THERMAL_STATUS_SHUTDOWN)) {
            val caps = MirrorTests.caps(status)
            assertEquals(3_200_000, caps.rate(8_000_000))
            assertEquals(960, caps.size(1280))
            assertEquals(720, caps.size(720))
            assertEquals(30, caps.maxFps)
        }
    }

    @Test
    fun `the bit rate never goes under the share's floor for heat`() {
        val caps = MirrorTests.caps(PowerManager.THERMAL_STATUS_SEVERE)
        assertEquals(ScreenMirror.Session.MIN_BITRATE, caps.rate(1_000_000))
        // Already under the floor: stays as it was.
        assertEquals(400_000, caps.rate(400_000))
    }

    @Test
    fun `heat is watched from Android 10`() {
        assertFalse(MirrorTests.canWatchHeat(28))
        assertTrue(MirrorTests.canWatchHeat(29))
    }

    @Test
    fun `the test switches go with the phone screen switch`() {
        assertTrue(MirrorTests.FEATURE in LinkPermissions.all.first { it.key == "screen" }.features)
    }
}

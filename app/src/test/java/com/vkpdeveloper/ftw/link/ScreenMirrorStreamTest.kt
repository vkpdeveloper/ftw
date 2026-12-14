package com.vkpdeveloper.ftw.link

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ScreenMirrorStreamTest {
    @Test
    fun `the frame keeps the screen's shape at the long side asked for`() {
        assertEquals(576 to 1280, ScreenMirror.Session.fit(1080, 2400, 1280))
        assertEquals(1280 to 576, ScreenMirror.Session.fit(2400, 1080, 1280))
    }

    @Test
    fun `the frame never grows past the screen`() {
        assertEquals(1080 to 2400, ScreenMirror.Session.fit(1080, 2400, 4000))
    }

    @Test
    fun `sizes stay even for the encoder`() {
        val (w, h) = ScreenMirror.Session.fit(1081, 2401, 999)
        assertEquals(0, w % 2)
        assertEquals(0, h % 2)
    }

    @Test
    fun `a long side asked for is kept within the phone's caps`() {
        val small = ScreenMirror.Session.target(1080, 2400, 100, 0)
        assertEquals(ScreenMirror.MIN_SIZE, maxOf(small.width, small.height))
        val big = ScreenMirror.Session.target(1440, 3200, 5000, 0)
        assertEquals(ScreenMirror.MAX_SIZE, maxOf(big.width, big.height))
    }

    @Test
    fun `the computer's bit rate is used within sane caps`() {
        assertEquals(4_000_000, ScreenMirror.Session.bitrateFor(720, 1600, 4_000_000))
        assertEquals(ScreenMirror.Session.MIN_BITRATE, ScreenMirror.Session.bitrateFor(720, 1600, 1_000))
        assertEquals(ScreenMirror.Session.MAX_BITRATE, ScreenMirror.Session.bitrateFor(720, 1600, 900_000_000))
    }

    @Test
    fun `without a bit rate from the computer the phone picks one from the size, as before`() {
        assertEquals(576 * 1280 * 4, ScreenMirror.Session.bitrateFor(576, 1280, 0))
        assertEquals(1_000_000, ScreenMirror.Session.bitrateFor(200, 400, 0))
        assertEquals(8_000_000, ScreenMirror.Session.bitrateFor(1080, 2400, 0))
    }

    @Test
    fun `key frames come rarely for a computer that asks for them, every 2 seconds for one that never does`() {
        assertEquals(60, ScreenMirror.Session.keyFrameSeconds(asksForKeys = true))
        assertEquals(2, ScreenMirror.Session.keyFrameSeconds(asksForKeys = false))
    }

    @Test
    fun `a still screen is sent again once a second, not five times`() {
        assertEquals(1_000_000L, ScreenMirror.REPEAT_US)
        // The stall check waits past the repeat before it starts a new encoder.
        assertTrue(KeyStall.STALL_MS * 1_000 > ScreenMirror.REPEAT_US)
    }

    @Test
    fun `30 frames a second while the computer only watches, 60 while it controls the phone`() {
        assertEquals(30, LiveVideo.maxFps(controlled = false))
        assertEquals(60, LiveVideo.maxFps(controlled = true))
    }

    @Test
    fun `a turned screen gets a landscape frame`() {
        val upright = ScreenMirror.Session.target(1080, 2400, 1280, 0)
        val turned = ScreenMirror.Session.target(2400, 1080, 1280, 0)
        assertEquals(upright.width, turned.height)
        assertEquals(upright.height, turned.width)
    }

    @Test
    fun `a tap on a frame that turned with the phone lands with no bars`() {
        val frame = ScreenMirror.Session.target(2560, 1152, 1280, 0)
        val plan = LinkControl.plan(listOf(LinkControl.Point(0.25f, 0.5f, 0), LinkControl.Point(0.25f, 0.5f, 50)), frame.width, frame.height, 2560, 1152)
        assertEquals(LinkControl.Plan.Press(LinkControl.Px(640f, 576f), LinkControl.TAP_MS), plan)
    }

    @Test
    fun `the computer can stop control itself`() {
        assertTrue("control.stop" in LinkControl.REQUESTS)
    }

    @Test
    fun `the computer can take control back after it stopped it`() {
        assertTrue(LinkControl.RESUME in LinkControl.REQUESTS)
        assertTrue(LinkControl.RESUME.startsWith("control."))
    }
}

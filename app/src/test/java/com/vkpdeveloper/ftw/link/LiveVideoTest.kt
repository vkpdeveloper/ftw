package com.vkpdeveloper.ftw.link

import android.app.Application
import android.media.MediaCodecInfo.CodecProfileLevel
import android.net.wifi.WifiManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LiveVideoTest {
    private val send = LiveVideoGate.Step(send = true, askKey = false)
    private val skip = LiveVideoGate.Step(send = false, askKey = false)
    private val skipAsk = LiveVideoGate.Step(send = false, askKey = true)
    private val mb = 1024L * 1024
    private val bitrate = 8_000_000

    private fun LiveVideoGate.delta(unacked: Long, now: Long, liveAck: Boolean = true) =
        step(config = false, key = false, size = 30_000, unacked = unacked, liveAck = liveAck, bitrate = bitrate, nowMs = now)

    private fun LiveVideoGate.key(unacked: Long, now: Long, liveAck: Boolean = true, size: Int = 100_000) =
        step(config = false, key = true, size = size, unacked = unacked, liveAck = liveAck, bitrate = bitrate, nowMs = now)

    @Test
    fun `an older computer keeps the 4 MB window and skips to the next key frame`() {
        val gate = LiveVideoGate()
        assertEquals(send, gate.delta(3 * mb, 0, liveAck = false))
        assertEquals(skipAsk, gate.delta(5 * mb, 10, liveAck = false))
        assertEquals(skip, gate.delta(5 * mb, 20, liveAck = false))
        assertEquals(send, gate.step(config = true, key = false, size = 30, unacked = 5 * mb, liveAck = false, bitrate = bitrate, nowMs = 30))
        assertEquals(send, gate.key(5 * mb, 40, liveAck = false))
        assertEquals(send, gate.delta(mb, 50, liveAck = false))
    }

    @Test
    fun `the window is a fraction of a second of video, with room for key frames`() {
        assertEquals(400_000L, LiveVideoGate.limit(8_000_000, 0))
        assertEquals(LiveVideoGate.MIN_LIMIT, LiveVideoGate.limit(1_000_000, 0))
        assertEquals(600_000L, LiveVideoGate.limit(1_000_000, 300_000))
        assertEquals(LiveVideoGate.LEGACY_MAX, LiveVideoGate.limit(12_000_000, 3 * mb))
        assertTrue(LiveVideoGate.lowMark(LiveVideoGate.MIN_LIMIT) > LiveVideoGate.LIVE_ACK_EVERY)
        assertEquals(100_000L, LiveVideoGate.lowMark(400_000))
    }

    @Test
    fun `once behind it drops frames until the computer catches up, then asks for one key frame`() {
        val gate = LiveVideoGate()
        assertEquals(send, gate.delta(50_000, 0))
        assertEquals(skip, gate.delta(500_000, 33))
        // Still behind, though under the window again: keeps dropping, asks nothing yet.
        assertEquals(skip, gate.delta(300_000, 66))
        assertEquals(skip, gate.delta(150_000, 100))
        // Caught up: one key frame is asked for, and deltas wait for it.
        assertEquals(skipAsk, gate.delta(60_000, 133))
        assertEquals(skip, gate.delta(0, 166))
        assertEquals(skip, gate.delta(0, 1_000))
        // No key frame yet after a second: ask once more.
        assertEquals(skipAsk, gate.delta(0, 1_133))
        assertEquals(send, gate.key(0, 1_166))
        assertEquals(send, gate.delta(30_000, 1_200))
    }

    @Test
    fun `a key frame that arrives once caught up is sent without asking for another`() {
        val gate = LiveVideoGate()
        assertEquals(skip, gate.delta(500_000, 0))
        assertEquals(send, gate.key(10_000, 50))
        assertEquals(send, gate.delta(40_000, 80))
    }

    @Test
    fun `a computer that never catches up still gets a key frame now and then`() {
        val gate = LiveVideoGate()
        assertEquals(skip, gate.delta(500_000, 0))
        assertEquals(skip, gate.delta(500_000, 1_900))
        assertEquals(skipAsk, gate.delta(500_000, 2_000))
        assertEquals(send, gate.key(500_000, 2_050))
    }

    @Test
    fun `a big key frame on its way does not count as falling behind`() {
        val gate = LiveVideoGate()
        assertEquals(send, gate.step(config = false, key = true, size = 300_000, unacked = 0, liveAck = true, bitrate = 1_000_000, nowMs = 0))
        assertEquals(send, gate.step(config = false, key = false, size = 5_000, unacked = 300_000, liveAck = true, bitrate = 1_000_000, nowMs = 33))
    }

    @Test
    fun `parameter sets always go`() {
        val gate = LiveVideoGate()
        assertEquals(skip, gate.delta(500_000, 0))
        assertEquals(send, gate.step(config = true, key = false, size = 30, unacked = 500_000, liveAck = true, bitrate = bitrate, nowMs = 10))
    }

    @Test
    fun `a new encoder starts clean`() {
        val gate = LiveVideoGate()
        assertEquals(skip, gate.delta(500_000, 0))
        gate.reset()
        assertEquals(send, gate.delta(50_000, 10))
    }

    @Test
    fun `key frames the computer asks for are spaced out`() {
        val asks = KeyFrameAsks(250)
        assertTrue(asks.take(1_000))
        assertFalse(asks.take(1_100))
        assertTrue(asks.take(1_250))
    }

    @Test
    fun `the H264 level fits the frame and rate, never below 3_1`() {
        assertEquals(CodecProfileLevel.AVCLevel31, LiveVideo.avcLevel(640, 360, 60))
        assertEquals(CodecProfileLevel.AVCLevel32, LiveVideo.avcLevel(576, 1280, 60))
        assertEquals(CodecProfileLevel.AVCLevel42, LiveVideo.avcLevel(1920, 864, 60))
        assertEquals(CodecProfileLevel.AVCLevel31, LiveVideo.avcLevel(1280, 720, 30))
        assertEquals(CodecProfileLevel.AVCLevel52, LiveVideo.avcLevel(3840, 2160, 60))
    }

    @Test
    @Suppress("DEPRECATION")
    fun `Wi-Fi asks for low latency where Android has it`() {
        assertEquals(listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF), LiveWifi.modes(28))
        assertEquals(listOf(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, WifiManager.WIFI_MODE_FULL_HIGH_PERF), LiveWifi.modes(29))
    }

    @Test
    fun `Wi-Fi stays awake while any stream runs, and only then`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val screen = Any()
        val camera = Any()
        LiveWifi.hold(app, screen)
        LiveWifi.hold(app, camera)
        assertTrue(LiveWifi.held)
        LiveWifi.release(screen)
        assertTrue(LiveWifi.held)
        LiveWifi.release(screen)
        assertTrue(LiveWifi.held)
        LiveWifi.release(camera)
        assertFalse(LiveWifi.held)
    }
}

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
        // A key frame on its way: room for it, and the window or as much again, whichever is less.
        assertEquals(300_000L + LiveVideoGate.MIN_LIMIT, LiveVideoGate.limit(1_000_000, 300_000, sinceKeyMs = 100))
        assertEquals(600_000L, LiveVideoGate.limit(8_000_000, 300_000, sinceKeyMs = 100))
        assertEquals(400_000L, LiveVideoGate.limit(8_000_000, 150_000, sinceKeyMs = 100))
        assertEquals(LiveVideoGate.LEGACY_MAX, LiveVideoGate.limit(12_000_000, 4 * mb, sinceKeyMs = 100))
        // Gone once it has had time to go.
        assertEquals(LiveVideoGate.MIN_LIMIT, LiveVideoGate.limit(1_000_000, 300_000, sinceKeyMs = 3_000))
        assertTrue(LiveVideoGate.lowMark(LiveVideoGate.MIN_LIMIT) > LiveVideoGate.LIVE_ACK_EVERY)
        assertTrue(LiveVideoGate.lowMark(LiveVideoGate.MIN_LIMIT) < LiveVideoGate.MIN_LIMIT)
        assertEquals(100_000L, LiveVideoGate.lowMark(400_000))
    }

    /** Seconds of video at [rate] that [bytes] are. */
    private fun seconds(bytes: Long, rate: Int) = bytes * 8.0 / rate

    /** The most that waits before [gate] drops a frame, at [rate], for deltas of a 30 fps stream from [from]. */
    private fun mostBeforeDrop(gate: LiveVideoGate, rate: Int, from: Long = 0, targets: LiveTargets = LiveTargets.NORMAL): Long {
        val step = (rate / 8 / 30).toLong()
        var unacked = 0L
        var now = from
        while (true) {
            val s = gate.step(config = false, key = false, size = step.toInt(), unacked = unacked, liveAck = true, bitrate = rate, nowMs = now, windowMs = targets.dropMs)
            if (!s.send) return unacked - step
            unacked += step
            now += 33
        }
    }

    @Test
    fun `what may wait stays near 0_4 s of video at the rate the encoder runs at`() {
        // At 8 and 2 Mbit/s, the 0.4 s window holds. Before, 2 Mbit/s under an 8 Mbit/s
        // ceiling let 400 KB wait: 1.6 s.
        for (rate in listOf(8_000_000, 2_000_000)) {
            val most = mostBeforeDrop(LiveVideoGate(), rate)
            assertTrue("$rate: ${seconds(most, rate)} s", seconds(most, rate) <= 0.41)
            assertTrue("$rate: ${seconds(most, rate)} s", seconds(most, rate) >= 0.35)
        }
        // At 500 kbit/s the two-ack-step floor sets it: about 1 s, half of it the ack step
        // (before: 2.1 s at the 128 KB floor, 6.4 s under an 8 Mbit/s ceiling).
        val low = mostBeforeDrop(LiveVideoGate(), 500_000)
        assertTrue("${seconds(low, 500_000)} s", seconds(low, 500_000) <= 1.05)
        assertTrue(seconds(low - LiveVideoGate.LIVE_ACK_EVERY, 500_000) <= 0.53)
    }

    @Test
    fun `while the person controls the phone, less video waits before frames drop`() {
        val fast = mostBeforeDrop(LiveVideoGate(), 8_000_000, targets = LiveTargets.INTERACTIVE)
        assertTrue("${seconds(fast, 8_000_000)} s", seconds(fast, 8_000_000) <= 0.23)
        assertTrue("${seconds(fast, 8_000_000)} s", seconds(fast, 8_000_000) >= 0.19)
        // At 2 Mbit/s the two-ack-step floor is about 0.26 s.
        val mid = mostBeforeDrop(LiveVideoGate(), 2_000_000, targets = LiveTargets.INTERACTIVE)
        assertTrue("${seconds(mid, 2_000_000)} s", seconds(mid, 2_000_000) <= 0.27)
        // At 500 kbit/s the floor sets both alike.
        assertEquals(
            mostBeforeDrop(LiveVideoGate(), 500_000),
            mostBeforeDrop(LiveVideoGate(), 500_000, targets = LiveTargets.INTERACTIVE),
        )
        // An older computer keeps the 4 MB rule whatever it is.
        assertEquals(
            send,
            LiveVideoGate().step(config = false, key = false, size = 30_000, unacked = 3 * mb, liveAck = false, bitrate = 8_000_000, nowMs = 0, windowMs = LiveTargets.INTERACTIVE.dropMs),
        )
    }

    @Test
    fun `interactive targets go with the phone screen switch`() {
        assertTrue(LiveTargets.FEATURE in LinkPermissions.all.first { it.key == "screen" }.features)
    }

    @Test
    fun `a key frame from a higher rate does not keep the window wide`() {
        val gate = LiveVideoGate()
        // A 300 KB key frame at 8 Mbit/s, then the rate drops to 2 Mbit/s.
        assertEquals(send, gate.step(config = false, key = true, size = 300_000, unacked = 0, liveAck = true, bitrate = 8_000_000, nowMs = 0))
        // While it may still be on the way (1.2 s at 2 Mbit/s), deltas behind it go.
        assertEquals(send, gate.step(config = false, key = false, size = 8_000, unacked = 330_000, liveAck = true, bitrate = 2_000_000, nowMs = 500))
        // Later, the window is 0.4 s at 2 Mbit/s again.
        val most = mostBeforeDrop(gate, 2_000_000, from = 2_000)
        assertTrue("${seconds(most, 2_000_000)} s", seconds(most, 2_000_000) <= 0.41)
    }

    @Test
    fun `a key frame bigger than the window at a low rate is not dropped behind`() {
        val gate = LiveVideoGate()
        // 500 kbit/s: a 60 KB key frame is about 1 s of video, more than the window.
        assertEquals(send, gate.step(config = false, key = true, size = 60_000, unacked = 20_000, liveAck = true, bitrate = 500_000, nowMs = 0))
        // Ack step left over, the key frame, and half a second of deltas behind it: still sent.
        for (n in 0 until 15) {
            val unacked = 80_000L + n * 2_000
            assertEquals(send, gate.step(config = false, key = false, size = 2_000, unacked = unacked, liveAck = true, bitrate = 500_000, nowMs = 33L * (n + 1)))
        }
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
    fun `the gate says while it holds frames back`() {
        val gate = LiveVideoGate()
        assertFalse(gate.held)
        assertEquals(skip, gate.delta(500_000, 0))
        assertTrue(gate.held)
        assertEquals(skipAsk, gate.delta(60_000, 100))
        assertTrue(gate.held)
        assertEquals(send, gate.key(0, 150))
        assertFalse(gate.held)
    }

    @Test
    fun `caught up once what waits is under the low mark`() {
        // 500 kbit/s: the 64 KB floor, and 48 KB to catch up.
        assertTrue(LiveVideoGate.caughtUp(48L * 1024, 500_000, 225))
        assertFalse(LiveVideoGate.caughtUp(48L * 1024 + 1, 500_000, 225))
        assertTrue(LiveVideoGate.caughtUp(0, 8_000_000))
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

    @Test
    fun `the live camera keeps a key frame a second only for computers that never ask for one`() {
        assertEquals(5, WebcamSession.keyFrameSeconds(asksForKeys = true))
        assertEquals(1, WebcamSession.keyFrameSeconds(asksForKeys = false))
    }
}

package com.vkpdeveloper.ftw.link

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MirrorAudioTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `a frame leads with its flags and a 7 byte time, like the screen's video`() {
        val body = ByteBuffer.wrap(byteArrayOf(9, 8, 7, 6, 5))
        body.position(1)
        val chunk = MirrorAudio.frame(MirrorAudio.FLAG_CONFIG, 0x0102_0304_0506_07L, body, 3)
        assertArrayEquals(byteArrayOf(2, 1, 2, 3, 4, 5, 6, 7, 8, 7, 6), chunk)
        assertEquals(4, body.position())
    }

    @Test
    fun `sound frames carry no flags`() {
        val chunk = MirrorAudio.frame(0, 1_000_000L, ByteBuffer.wrap(byteArrayOf(1, 2)), 2)
        assertEquals(0, chunk[0].toInt())
        assertEquals(MirrorAudio.HEADER + 2, chunk.size)
        val pts = (1..7).fold(0L) { acc, i -> (acc shl 8) or (chunk[i].toLong() and 0xff) }
        assertEquals(1_000_000L, pts)
    }

    @Test
    fun `the clock counts frames from the first read`() {
        val clock = AudioClock(48_000)
        // 1024 frames are 21333 us at 48 kHz.
        assertEquals(1_000_000L - 21_333, clock.next(1_000_000L, 1024))
        assertEquals(1_000_000L - 21_333 + 21_333, clock.next(1_021_400L, 1024))
        assertEquals(1_000_000L - 21_333 + 42_666, clock.next(1_042_700L, 1024))
    }

    @Test
    fun `reads that come in a burst never step the clock back`() {
        val clock = AudioClock(48_000)
        var last = clock.next(5_000_000L, 1024)
        repeat(10) {
            val next = clock.next(5_000_100L, 1024)
            assertTrue(next > last)
            last = next
        }
    }

    @Test
    fun `after a gap the clock starts again from now`() {
        val clock = AudioClock(48_000)
        val first = clock.next(1_000_000L, 1024)
        val later = clock.next(3_000_000L, 1024)
        assertEquals(3_000_000L - 21_333, later)
        assertTrue(later > first)
    }

    @Test
    fun `the state names the stream only while sound flows`() {
        val on = MirrorAudio.state(true, stream = 7)
        assertTrue(on.getBoolean("on"))
        assertEquals(7, on.getInt("stream"))
        assertEquals("aac", on.getString("codec"))
        assertEquals(48_000, on.getInt("rate"))
        assertEquals(2, on.getInt("channels"))

        val off = MirrorAudio.state(false, MirrorAudio.REASON_PERMISSION)
        assertFalse(off.getBoolean("on"))
        assertEquals("permission", off.getString("reason"))
        assertFalse(off.has("stream"))
    }

    @Test
    fun `only Android 10 and up can share the phone's sound`() {
        assertFalse(MirrorAudio.supported(28))
        assertTrue(MirrorAudio.supported(29))
        assertTrue(MirrorAudio.supported(36))
    }

    @Test
    fun `Android shows its dialog until it was refused for good`() {
        assertTrue(MirrorAudio.dialogWillShow(askedBefore = false, rationale = false))
        assertTrue(MirrorAudio.dialogWillShow(askedBefore = true, rationale = true))
        assertFalse(MirrorAudio.dialogWillShow(askedBefore = true, rationale = false))
    }

    @Test
    fun `the phone's sound goes with the phone screen switch`() {
        assertEquals("screen", LinkPermissions.accessFor("screen.audio.set")?.key)
        assertEquals("screen", LinkPermissions.accessFor("screen.audio")?.key)
        LinkPermissions.clear(context)
        val screen = LinkPermissions.all.first { it.key == "screen" }
        LinkPermissions.set(context, "aaaa", screen, false)
        val hello = JSONObject().put("t", "hello").put("features", JSONArray(listOf("screen", MirrorAudio.FEATURE, "files")))
        val filtered = LinkPermissions.filterHello(context, "aaaa", hello).getJSONArray("features")
        assertEquals(listOf("files"), List(filtered.length()) { filtered.getString(it) })
        assertFalse(LinkPermissions.allows(context, "aaaa", "screen.audio.set"))
        LinkPermissions.forget(context, "aaaa")
    }

    @Test
    fun `silence sends nothing until there is sound`() {
        val gate = SoundGate()
        assertFalse(gate.open(0))
        gate.heard(0, 0)
        gate.heard(21, -1)
        assertFalse(gate.open(21))
        // Dither under the silent mark is still silence.
        gate.heard(42, MuteCheck.SILENT_PEAK)
        assertFalse(gate.open(42))
    }

    @Test
    fun `sound sends at once, and goes on for half a second of silence after`() {
        val gate = SoundGate()
        gate.heard(1_000, 2_000)
        assertTrue(gate.open(1_000))
        gate.heard(1_200, 0)
        assertTrue(gate.open(1_200))
        assertTrue(gate.open(1_000 + SoundGate.HOLD_MS))
        assertFalse(gate.open(1_001 + SoundGate.HOLD_MS))
        // A pause shorter than that between sounds never closes it.
        gate.heard(1_400, 500)
        assertTrue(gate.open(1_800))
        // Sound after a long silence opens it again straight away.
        assertFalse(gate.open(5_000))
        gate.heard(5_000, MuteCheck.SILENT_PEAK + 1)
        assertTrue(gate.open(5_000))
    }

    @Test
    fun `capture stops only after a long silence that nobody watches and nothing plays in`() {
        val long = MirrorAudio.PARK_AFTER_MS
        assertTrue(MirrorAudio.parks(pictureQuiet = true, playing = false, shutMs = long))
        assertFalse(MirrorAudio.parks(pictureQuiet = true, playing = false, shutMs = long - 1))
        assertFalse(MirrorAudio.parks(pictureQuiet = false, playing = false, shutMs = long * 10))
        assertFalse(MirrorAudio.parks(pictureQuiet = true, playing = true, shutMs = long * 10))
    }
}

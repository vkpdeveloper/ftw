package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.MuteCheck.State
import com.vkpdeveloper.ftw.link.MuteCheck.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MuteCheckTest {
    /** One read is about 21 ms of sound at 48 kHz. */
    private val read = 21L
    private val loud = 5_000
    private val quiet = 0

    /** Feeds reads of [peak] every 21 ms from [from] until [until]; the first step other than NONE, with its time. */
    private fun MuteCheck.feed(from: Long, until: Long, peak: Int): Pair<Step, Long> {
        var t = from
        while (t <= until) {
            val step = sound(t, peak)
            if (step != Step.NONE) return step to t
            t += read
        }
        return Step.NONE to t
    }

    /** A check that muted at [at], once sound had flowed. */
    private fun mutedAt(at: Long = 1_000): MuteCheck {
        val check = MuteCheck()
        check.want(on = true, unsupported = false)
        assertEquals(Step.MUTE, check.feed(0, at - read, loud).first)
        check.muted(at)
        return check
    }

    @Test
    fun `off until the computer asks`() {
        val check = MuteCheck()
        assertEquals(State.OFF, check.state)
        assertEquals(Step.NONE, check.feed(0, 2_000, loud).first)
        assertFalse(check.listening)
        assertFalse(check.holding)
    }

    @Test
    fun `waits for sound to flow before it mutes`() {
        val check = MuteCheck()
        check.want(on = true, unsupported = false)
        assertEquals(State.WAITING, check.state)
        assertTrue(check.listening)
        // Silence never mutes.
        assertEquals(Step.NONE, check.feed(0, 2_000, quiet).first)
        // Sound for about 300 ms does.
        val (step, t) = check.feed(3_000, 4_000, loud)
        assertEquals(Step.MUTE, step)
        assertTrue(t - 3_000 >= MuteCheck.FLOW_MS)
        assertTrue(t - 3_000 < MuteCheck.FLOW_MS + read)
    }

    @Test
    fun `short gaps between beats still count as flowing, long ones start over`() {
        val check = MuteCheck()
        check.want(on = true, unsupported = false)
        assertEquals(Step.NONE, check.sound(0, loud))
        assertEquals(Step.NONE, check.sound(100, loud))
        assertEquals(Step.NONE, check.sound(150, quiet))
        assertEquals(Step.NONE, check.sound(200, loud))
        assertEquals(Step.MUTE, check.sound(300, loud))

        val again = MuteCheck()
        again.want(on = true, unsupported = false)
        assertEquals(Step.NONE, again.sound(0, loud))
        assertEquals(Step.NONE, again.sound(100, loud))
        // 160 ms since the last loud read: starts over from here.
        assertEquals(Step.NONE, again.sound(260, loud))
        assertEquals(Step.NONE, again.sound(360, loud))
        assertEquals(Step.NONE, again.sound(460, loud))
        assertEquals(Step.MUTE, again.sound(560, loud))
    }

    @Test
    fun `sound that keeps flowing after the mute confirms it`() {
        val check = mutedAt(1_000)
        assertEquals(State.CHECKING, check.state)
        assertTrue(check.holding)
        assertTrue(check.listening)
        val (step, t) = check.feed(1_021, 3_000, loud)
        assertEquals(Step.CONFIRMED, step)
        assertTrue(t - 1_000 >= MuteCheck.CHECK_MS)
        assertEquals(State.MUTED, check.state)
        assertFalse(check.listening)
        assertTrue(check.holding)
    }

    @Test
    fun `capture that goes silent with the phone backs off`() {
        val check = mutedAt(1_000)
        // What was already captured plays out first, then silence.
        assertEquals(Step.NONE, check.feed(1_021, 1_120, loud).first)
        val (step, t) = check.feed(1_141, 3_000, quiet)
        assertEquals(Step.BACK_OFF, step)
        assertTrue(t - 1_141 >= MuteCheck.SILENT_RUN_MS)
        assertEquals(State.BACKED_OFF, check.state)
        assertFalse(check.holding)
        // Never again this share, even when asked again.
        assertEquals(Step.NONE, check.want(on = false, unsupported = false))
        assertEquals(Step.NONE, check.want(on = true, unsupported = false))
        assertEquals(State.BACKED_OFF, check.state)
        assertEquals(Step.NONE, check.feed(4_000, 6_000, loud).first)
    }

    @Test
    fun `dither below the silent level still counts as silence`() {
        val check = mutedAt(1_000)
        assertEquals(Step.BACK_OFF, check.feed(1_021, 3_000, MuteCheck.SILENT_PEAK).first)
    }

    @Test
    fun `quiet sound that isn't silence is not a back off`() {
        val check = mutedAt(1_000)
        assertEquals(Step.CONFIRMED, check.feed(1_021, 3_000, MuteCheck.SILENT_PEAK + 1).first)
    }

    @Test
    fun `a pause that starts late in the check is the music, not the mute`() {
        val check = mutedAt(1_000)
        assertEquals(Step.NONE, check.feed(1_021, 1_000 + MuteCheck.GRACE_MS + 30, loud).first)
        val (step, _) = check.feed(1_000 + MuteCheck.GRACE_MS + 51, 4_000, quiet)
        assertEquals(Step.CONFIRMED, step)
    }

    @Test
    fun `a short silence right after the mute is not enough`() {
        val check = mutedAt(1_000)
        assertEquals(Step.NONE, check.feed(1_021, 1_300, quiet).first)
        assertEquals(Step.CONFIRMED, check.feed(1_321, 4_000, loud).first)
    }

    @Test
    fun `reads with no level are skipped`() {
        val check = mutedAt(1_000)
        assertEquals(Step.NONE, check.feed(1_021, 1_500, -1).first)
        assertEquals(State.CHECKING, check.state)
    }

    @Test
    fun `a phone remembered as unsupported never mutes`() {
        val check = MuteCheck()
        assertEquals(Step.NONE, check.want(on = true, unsupported = true))
        assertEquals(State.BACKED_OFF, check.state)
        assertEquals(Step.NONE, check.feed(0, 3_000, loud).first)
    }

    @Test
    fun `the person's own volume lets go`() {
        val check = mutedAt(1_000)
        assertEquals(Step.NONE, check.volume(0))
        assertEquals(Step.LET_GO, check.volume(4))
        assertEquals(State.LET_GO, check.state)
        assertFalse(check.holding)
        // Nothing to put back after, and no new mute this share.
        assertEquals(Step.NONE, check.end())
        val confirmed = mutedAt(1_000)
        confirmed.feed(1_021, 3_000, loud)
        assertEquals(Step.LET_GO, confirmed.volume(1))
        assertEquals(Step.NONE, confirmed.want(on = true, unsupported = false))
        assertEquals(Step.NONE, confirmed.feed(4_000, 6_000, loud).first)
    }

    @Test
    fun `the volume is only watched while holding`() {
        val check = MuteCheck()
        check.want(on = true, unsupported = false)
        assertEquals(Step.NONE, check.volume(7))
        assertEquals(State.WAITING, check.state)
    }

    @Test
    fun `a mute that didn't happen holds nothing`() {
        val check = MuteCheck()
        check.want(on = true, unsupported = false)
        assertEquals(Step.MUTE, check.feed(0, 1_000, loud).first)
        check.skipped()
        assertEquals(State.LET_GO, check.state)
        assertEquals(Step.NONE, check.feed(1_000, 3_000, loud).first)
        assertEquals(Step.NONE, check.end())
    }

    @Test
    fun `turning it off or ending puts the volume back only while held`() {
        assertEquals(Step.RESTORE, mutedAt().want(on = false, unsupported = false))
        assertEquals(Step.RESTORE, mutedAt().end())
        val confirmed = mutedAt(1_000)
        confirmed.feed(1_021, 3_000, loud)
        assertEquals(Step.RESTORE, confirmed.end())
        assertEquals(State.OFF, confirmed.state)
        val waiting = MuteCheck()
        waiting.want(on = true, unsupported = false)
        assertEquals(Step.NONE, waiting.want(on = false, unsupported = false))
        assertEquals(Step.NONE, waiting.end())
    }

    @Test
    fun `turned off and on again waits for sound again`() {
        val check = mutedAt(1_000)
        check.want(on = false, unsupported = false)
        assertEquals(Step.NONE, check.want(on = true, unsupported = false))
        assertEquals(State.WAITING, check.state)
        // Asking again while waiting changes nothing.
        assertEquals(Step.NONE, check.want(on = true, unsupported = false))
        assertEquals(Step.MUTE, check.feed(5_000, 6_000, loud).first)
    }

    @Test
    fun `two misses in a row are remembered`() {
        assertFalse(MuteCheck.remembered(0))
        assertFalse(MuteCheck.remembered(1))
        assertTrue(MuteCheck.remembered(2))
        assertTrue(MuteCheck.remembered(3))
    }

    @Test
    fun `peak reads 16-bit samples in place`() {
        val pcm = ByteBuffer.allocateDirect(12).order(ByteOrder.LITTLE_ENDIAN)
        for ((i, sample) in listOf(12, -300, 200, -32_768, 9_000).withIndex()) pcm.putShort(i * 2, sample.toShort())
        assertEquals(300, MuteCheck.peak(pcm, 6, ByteOrder.LITTLE_ENDIAN))
        assertEquals(32_768, MuteCheck.peak(pcm, 8, ByteOrder.LITTLE_ENDIAN))
        assertEquals(0, pcm.position())
        // An odd length leaves the half sample out.
        assertEquals(300, MuteCheck.peak(pcm, 7, ByteOrder.LITTLE_ENDIAN))
        assertEquals(0, MuteCheck.peak(pcm, 0, ByteOrder.LITTLE_ENDIAN))
        val big = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN)
        big.putShort(0, (-5).toShort()).putShort(2, 400.toShort())
        assertEquals(400, MuteCheck.peak(big, 4, ByteOrder.BIG_ENDIAN))
    }

    @Test
    fun `silence peaks at zero`() {
        val pcm = ByteBuffer.allocateDirect(4096)
        assertEquals(0, MuteCheck.peak(pcm, 4096))
    }
}

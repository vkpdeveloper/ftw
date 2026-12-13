package com.vkpdeveloper.ftw.link

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * When to silence the phone during one share's sound, and whether that
 * worked (`mirror.audio.mute`). Pure, so tests can run it; [PhoneMute] does
 * what it says on the phone.
 *
 * It waits for sound to flow ([flowMs] of loud reads, short gaps allowed),
 * so the check has something to compare, then asks for the mute. Playback
 * capture normally hears apps before the media volume, but on phones where
 * it follows the volume the capture goes to digital silence: a silent run
 * of [silentRunMs] that starts within [graceMs] of the mute backs off for
 * the rest of the share. Past [checkMs] the mute counts as working. A media
 * volume other than 0 while muted is the person's own change: it lets go.
 */
internal class MuteCheck(
    private val loudPeak: Int = LOUD_PEAK,
    private val silentPeak: Int = SILENT_PEAK,
    private val flowMs: Long = FLOW_MS,
    private val gapMs: Long = GAP_MS,
    private val graceMs: Long = GRACE_MS,
    private val silentRunMs: Long = SILENT_RUN_MS,
    private val checkMs: Long = CHECK_MS,
) {
    enum class State {
        /** The computer doesn't want the phone muted. */
        OFF,
        /** Wanted: waiting for sound to flow. */
        WAITING,
        /** Muted a moment ago: watching that the capture still hears sound. */
        CHECKING,
        /** Muted, and the capture still hears it. */
        MUTED,
        /** The capture went silent with the phone: not muted again this share. */
        BACKED_OFF,
        /** Not holding a mute this share: the person changed the volume, or it was already 0. */
        LET_GO,
    }

    enum class Step {
        NONE,
        /** Mute now; answer with [muted] or [skipped]. */
        MUTE,
        /** Put the saved volume back. */
        RESTORE,
        /** The capture follows the volume: put it back and say so. */
        BACK_OFF,
        /** The mute held through the check. */
        CONFIRMED,
        /** The person changed the volume: forget the saved one, put nothing back. */
        LET_GO,
    }

    var state = State.OFF
        private set

    /** Backed off once this share: a later ask doesn't try again. */
    private var backedOff = false
    private var flowFrom = NONE_MS
    private var lastLoud = NONE_MS
    private var mutedAt = NONE_MS
    private var silentFrom = NONE_MS

    /** Whether reads should measure their level. */
    val listening: Boolean get() = state == State.WAITING || state == State.CHECKING

    /** Whether a mute is held, so the volume is watched and put back. */
    val holding: Boolean get() = state == State.CHECKING || state == State.MUTED

    /** The computer's choice; [unsupported] when the phone is remembered as one whose capture follows the volume. */
    fun want(on: Boolean, unsupported: Boolean): Step {
        if (!on) {
            val held = holding
            state = State.OFF
            return if (held) Step.RESTORE else Step.NONE
        }
        if (state != State.OFF) return Step.NONE
        state = if (unsupported || backedOff) State.BACKED_OFF else State.WAITING
        flowFrom = NONE_MS
        lastLoud = NONE_MS
        return Step.NONE
    }

    /** One read of captured sound at [nowMs], with its loudest sample (0..32768). */
    fun sound(nowMs: Long, peak: Int): Step = when (state) {
        State.WAITING -> waiting(nowMs, peak)
        State.CHECKING -> checking(nowMs, peak)
        else -> Step.NONE
    }

    /** The phone went quiet at [nowMs]. */
    fun muted(nowMs: Long) {
        if (state != State.WAITING) return
        state = State.CHECKING
        mutedAt = nowMs
        silentFrom = NONE_MS
    }

    /** The mute didn't happen (the volume was 0 already, or Android refused): nothing held this share. */
    fun skipped() {
        if (state == State.WAITING) state = State.LET_GO
    }

    /** The media volume read while holding. */
    fun volume(level: Int): Step {
        if (!holding || level == 0) return Step.NONE
        state = State.LET_GO
        return Step.LET_GO
    }

    /** The sound or the share ended. */
    fun end(): Step {
        val held = holding
        state = State.OFF
        return if (held) Step.RESTORE else Step.NONE
    }

    private fun waiting(nowMs: Long, peak: Int): Step {
        if (peak >= loudPeak) {
            if (flowFrom == NONE_MS || nowMs - lastLoud > gapMs) flowFrom = nowMs
            lastLoud = nowMs
        } else if (flowFrom != NONE_MS && nowMs - lastLoud > gapMs) {
            flowFrom = NONE_MS
        }
        return if (flowFrom != NONE_MS && nowMs - flowFrom >= flowMs) Step.MUTE else Step.NONE
    }

    private fun checking(nowMs: Long, peak: Int): Step {
        if (peak in 0..silentPeak) {
            if (silentFrom == NONE_MS) silentFrom = nowMs
        } else if (peak > silentPeak) {
            silentFrom = NONE_MS
        }
        if (silentFrom != NONE_MS && silentFrom - mutedAt <= graceMs && nowMs - silentFrom >= silentRunMs) {
            state = State.BACKED_OFF
            backedOff = true
            return Step.BACK_OFF
        }
        if (nowMs - mutedAt >= checkMs) {
            state = State.MUTED
            return Step.CONFIRMED
        }
        return Step.NONE
    }

    companion object {
        /** About -40 dBFS: sound that is clearly playing. */
        const val LOUD_PEAK = 328
        /** About -66 dBFS: digital silence, give or take dither. */
        const val SILENT_PEAK = 16
        const val FLOW_MS = 300L
        /** Quiet between beats that still counts as flowing. */
        const val GAP_MS = 120L
        const val GRACE_MS = 600L
        const val SILENT_RUN_MS = 400L
        const val CHECK_MS = 1_200L
        /** Back-offs on this many shares in a row mark the phone as unsupported. */
        const val MISSES_TO_REMEMBER = 2

        private const val NONE_MS = Long.MIN_VALUE

        /** The loudest 16-bit PCM sample in the first [length] bytes of [pcm], read in place (its position is kept). */
        fun peak(pcm: ByteBuffer, length: Int, order: ByteOrder = ByteOrder.nativeOrder()): Int {
            val end = minOf(length, pcm.limit()) and 1.inv()
            val lowFirst = order == ByteOrder.LITTLE_ENDIAN
            var loudest = 0
            var i = 0
            while (i < end) {
                val a = pcm.get(i).toInt() and 0xff
                val b = pcm.get(i + 1).toInt() and 0xff
                val sample = (if (lowFirst) (b shl 8) or a else (a shl 8) or b).toShort().toInt()
                val level = if (sample < 0) -sample else sample
                if (level > loudest) loudest = level
                i += 2
            }
            return loudest
        }

        /** Whether a phone is remembered as unsupported after [misses] back-offs in a row. */
        fun remembered(misses: Int): Boolean = misses >= MISSES_TO_REMEMBER
    }
}

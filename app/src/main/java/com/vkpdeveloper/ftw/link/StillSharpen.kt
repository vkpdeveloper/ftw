package com.vkpdeveloper.ftw.link

/**
 * Sharpens the computer's picture once the phone's screen stops moving.
 *
 * Frames sent while the screen moves (a scroll, an animation) are cut down to
 * fit the bit rate, so text in the last of them comes out soft. The encoder
 * repeats a still screen's last picture every second
 * ([ScreenMirror.REPEAT_US]), each repeat a little sharper; that used to come
 * five times a second, now only once, so the text would take seconds to
 * sharpen. So after a run of motion ([minRun] frames, each within [runGapMs]
 * of the one before) that ended in a frame that was not a key frame, once
 * [quietMs] pass with no frame [due] says to ask the encoder for one key
 * frame: the next repeat then comes out whole and sharp. A blinking cursor
 * or a ticking clock is no run, so it asks for nothing. Pure; the drain
 * thread asks it every turn.
 */
internal class StillSharpen(
    private val minRun: Int = MIN_RUN,
    private val runGapMs: Long = RUN_GAP_MS,
    private val quietMs: Long = QUIET_MS,
) {
    private var last = NONE
    private var run = 0
    private var armed = false

    /** The encoder gave a frame at [nowMs]; [key] when it was a key frame, which is sharp already. */
    fun frame(nowMs: Long, key: Boolean) {
        run = if (last != NONE && nowMs - last <= runGapMs) run + 1 else 1
        last = nowMs
        if (key) armed = false else if (run >= minRun) armed = true
    }

    /** True once, when a key frame should be asked for now. */
    fun due(nowMs: Long): Boolean {
        if (!armed || nowMs - last < quietMs) return false
        armed = false
        return true
    }

    /** A new encoder starts with a key frame of its own. */
    fun reset() {
        last = NONE
        run = 0
        armed = false
    }

    companion object {
        /** A scroll or an animation gives many frames close together; a cursor's blink gives one. */
        const val MIN_RUN = 4
        const val RUN_GAP_MS = 100L
        /** Still this long: the scroll has stopped. */
        const val QUIET_MS = 300L
        private const val NONE = Long.MIN_VALUE
    }
}

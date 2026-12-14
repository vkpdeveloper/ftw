package com.vkpdeveloper.ftw.link

/**
 * Gets the screen as it is now to the computer when the encoder has nothing
 * to send.
 *
 * After frames were held back for a slow link ([LiveVideoGate]), or the
 * computer lost its picture (`screen.key`), the share waits for a key frame,
 * and the encoder makes one only from a new picture of the screen. Android
 * is asked to repeat a still screen's last picture every second
 * (`KEY_REPEAT_PREVIOUS_FRAME_AFTER`), but not every phone's encoder does;
 * there a still screen gives nothing at all, so the computer keeps showing
 * the picture from before the drop, often the moment before a tap's answer,
 * until something on the screen changes.
 *
 * So once a key frame is wanted, what waits for an ack has drained, and the
 * encoder gave nothing for [stallMs], [due] says to start a new encoder,
 * which always begins with a key frame of the screen as it is. At most once
 * per [gapMs]. Where the encoder does repeat, a frame comes within a second
 * and this never fires. Pure; the drain thread asks it every turn.
 */
internal class KeyStall(private val stallMs: Long = STALL_MS, private val gapMs: Long = GAP_MS) {
    private var lastOutput = NONE
    private var lastFire = NONE
    private var asked = false

    /** The encoder was asked for a key frame (by the gate or the computer). */
    fun asked() {
        asked = true
    }

    /** The encoder gave a frame at [nowMs]; [key] when it was a key frame. */
    fun output(nowMs: Long, key: Boolean) {
        lastOutput = nowMs
        if (key) asked = false
    }

    /** A new encoder started at [nowMs]: it begins with a key frame, so nothing waits for one. */
    fun restarted(nowMs: Long) {
        asked = false
        lastOutput = nowMs
    }

    /**
     * True when a new encoder should start now. [held]: the gate holds frames
     * back ([LiveVideoGate.held]); [drained]: what waits for an ack is back
     * under the gate's low mark, so a key frame would go.
     */
    fun due(nowMs: Long, held: Boolean, drained: Boolean): Boolean {
        if (lastOutput == NONE) lastOutput = nowMs
        if (!(asked || held) || !drained) return false
        if (nowMs - lastOutput < stallMs) return false
        if (lastFire != NONE && nowMs - lastFire < gapMs) return false
        lastFire = nowMs
        asked = false
        // The new encoder starts counting afresh.
        lastOutput = nowMs
        return true
    }

    /** How long the encoder has given nothing, at [nowMs]; null before it was first asked. */
    fun idleMs(nowMs: Long): Long? = if (lastOutput == NONE) null else (nowMs - lastOutput).coerceAtLeast(0)

    companion object {
        /** Past the one-second repeat ([ScreenMirror.REPEAT_US]), with room for a slow encoder. */
        const val STALL_MS = 1_200L
        const val GAP_MS = 2_000L
        private const val NONE = Long.MIN_VALUE
    }
}

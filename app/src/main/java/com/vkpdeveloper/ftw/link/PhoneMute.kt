package com.vkpdeveloper.ftw.link

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.core.content.edit

/**
 * `mirror.audio.mute`: while the phone's sound plays on the computer, the
 * phone itself goes quiet, and its media volume comes back when the sound
 * stops. Android lets an app capture what others play but not stop the
 * phone from playing it too, so this sets the media volume to 0 and puts it
 * back after; playback capture hears apps before that volume on stock
 * Android, so the computer keeps full sound.
 *
 * The computer asks with `mutePhone` in `screen.audio.set`. [MuteCheck]
 * decides when to mute and checks that the capture still hears sound; on
 * phones where it follows the volume, the volume comes straight back and
 * the computer is told `unsupported`. Two such shares in a row and the phone
 * stops trying until its system is updated.
 *
 * The volume to restore is kept with a marker in its own preferences, so a
 * crash or a kill mid-share is undone on the next process start. It is put
 * back only while the volume is still 0, never above what was saved. A
 * change of the media volume while muted, from the phone's keys or from the
 * computer, is the person's choice: the saved one is forgotten.
 */
object PhoneMute {
    const val FEATURE = "mirror.audio.mute"
    /** Event: the mute's state, to a computer that asked with `mutePhone`. */
    const val EVENT = "screen.audio.mute"

    const val ON = "on"
    const val OFF = "off"
    const val UNSUPPORTED = "unsupported"

    /** The volume is read this often while muted, to notice the person's own change. */
    const val POLL_MS = 250L

    private const val PREFS = "phone_mute"
    private const val HELD = "held"
    private const val SAVED = "saved"
    private const val MISSES = "misses"
    /** The system build the phone was found unsupported on; a new one tries again. */
    private const val UNSUPPORTED_ON = "unsupported_on"
    private const val TAG = "PhoneMute"

    /** The capture this runs for; null while no sound plays. */
    private var owner: Any? = null
    private var check: MuteCheck? = null
    private var tell: ((String) -> Unit)? = null
    /** The last state told, so only changes go out. */
    private var told: String? = null
    private var lastPoll = 0L

    /** Sound started for a share: [wanted] is the computer's `mutePhone`; [tell] is null for a computer that didn't ask. */
    @Synchronized
    fun begin(context: Context, capture: Any, wanted: Boolean, tell: ((String) -> Unit)?) {
        if (owner != null && owner !== capture) end(context, owner!!)
        owner = capture
        check = MuteCheck()
        this.tell = tell
        told = null
        want(context, capture, wanted, tell)
    }

    /** A later `screen.audio.set` for the same sound. */
    @Synchronized
    fun want(context: Context, capture: Any, wanted: Boolean, tell: ((String) -> Unit)?) {
        if (owner !== capture) return
        val check = check ?: return
        if (tell != null) this.tell = tell
        val step = check.want(wanted, unsupported(context))
        if (step == MuteCheck.Step.RESTORE) restore(context)
        say()
    }

    /** Whether reads should measure their level for [capture]: true for level, false for the volume only, null for neither. */
    @Synchronized
    fun listening(capture: Any): Boolean? {
        val check = check?.takeIf { owner === capture } ?: return null
        return when {
            check.listening -> true
            check.holding -> false
            else -> null
        }
    }

    /** One read for [capture] at [nowMs], with its loudest sample, or -1 when not measured. */
    @Synchronized
    fun step(context: Context, capture: Any, nowMs: Long, peak: Int) {
        if (owner !== capture) return
        val check = check ?: return
        if (check.holding && nowMs - lastPoll >= POLL_MS) {
            lastPoll = nowMs
            val level = runCatching { audio(context)?.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull()
            if (level != null && check.volume(level) == MuteCheck.Step.LET_GO) {
                // The person's own volume: nothing to put back.
                forget(context)
                say()
                return
            }
        }
        if (peak < 0) return
        when (check.sound(nowMs, peak)) {
            MuteCheck.Step.MUTE -> if (mute(context)) {
                check.muted(nowMs)
                lastPoll = nowMs
            } else {
                check.skipped()
            }
            MuteCheck.Step.BACK_OFF -> {
                restore(context)
                missed(context)
            }
            MuteCheck.Step.CONFIRMED -> worked(context)
            else -> {}
        }
        say()
    }

    /** The sound for [capture] stopped, or its share or connection ended: the volume comes back. */
    @Synchronized
    fun end(context: Context, capture: Any) {
        if (owner !== capture) return
        val step = check?.end()
        if (step == MuteCheck.Step.RESTORE) restore(context)
        owner = null
        check = null
        tell = null
        told = null
    }

    /** At process start: a volume left at 0 by a share that never ended (a crash or a kill) comes back. */
    @Synchronized
    fun restoreLeftover(context: Context) {
        if (owner != null) return
        if (!prefs(context).getBoolean(HELD, false)) return
        Log.i(TAG, "Putting back the media volume a share left at 0")
        restore(context)
    }

    // ---- on the phone ------------------------------------------------------

    /** Saves the media volume and sets it to 0; false when it was 0 already or Android kept it up. */
    private fun mute(context: Context): Boolean {
        val audio = audio(context) ?: return false
        return try {
            if (audio.isVolumeFixed) return false
            val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (now <= 0) return false
            // Saved first, so a kill right after still puts it back.
            prefs(context).edit(commit = true) { putBoolean(HELD, true).putInt(SAVED, now) }
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return true
            // A floor above 0, or a refusal: leave it as it was.
            restore(context)
            false
        } catch (e: Exception) {
            Log.w(TAG, "Could not lower the media volume", e)
            restore(context)
            false
        }
    }

    /** Puts the saved volume back while the volume is still our 0, then forgets it. Never throws. */
    private fun restore(context: Context) {
        val prefs = prefs(context)
        val saved = prefs.getInt(SAVED, -1)
        if (prefs.getBoolean(HELD, false) && saved > 0) {
            runCatching {
                val audio = audio(context) ?: return@runCatching
                if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, saved.coerceAtMost(max), 0)
                }
            }.onFailure { Log.w(TAG, "Could not put the media volume back", it) }
        }
        forget(context)
    }

    private fun forget(context: Context) {
        runCatching { prefs(context).edit(commit = true) { remove(HELD).remove(SAVED) } }
    }

    /** The capture went silent with the phone: once more in a row, and the phone is remembered. */
    private fun missed(context: Context) {
        val prefs = prefs(context)
        val misses = prefs.getInt(MISSES, 0) + 1
        prefs.edit {
            putInt(MISSES, misses)
            if (MuteCheck.remembered(misses)) putString(UNSUPPORTED_ON, Build.FINGERPRINT)
        }
        Log.i(TAG, "The shared sound follows the media volume on this phone ($misses in a row)")
    }

    private fun worked(context: Context) {
        val prefs = prefs(context)
        if (prefs.getInt(MISSES, 0) != 0 || prefs.contains(UNSUPPORTED_ON)) prefs.edit { remove(MISSES).remove(UNSUPPORTED_ON) }
    }

    private fun unsupported(context: Context): Boolean =
        prefs(context).getString(UNSUPPORTED_ON, null)?.let { it == Build.FINGERPRINT } == true

    /** Tells the computer when the state changed. */
    private fun say() {
        val check = check ?: return
        val tell = tell ?: return
        val state = when (check.state) {
            MuteCheck.State.CHECKING, MuteCheck.State.MUTED -> ON
            MuteCheck.State.BACKED_OFF -> UNSUPPORTED
            else -> OFF
        }
        if (state == told) return
        // Nothing to say before the first change from off.
        if (told == null && state == OFF) {
            told = OFF
            return
        }
        told = state
        runCatching { tell(state) }
    }

    private fun audio(context: Context): AudioManager? = context.getSystemService(AudioManager::class.java)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

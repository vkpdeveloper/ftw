package com.vkpdeveloper.ftw.link

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import kotlin.math.roundToInt

/**
 * The screen share's test switches, each off unless the computer asks for it
 * (a `screen.start` / `screen.set` field of the same name, from a computer
 * that saw [FEATURE] in the phone's hello), like the low-latency encoder test
 * ([LowLatencyEncoder]):
 *
 * - [FRAME_RATE]: the encoder is told the frame rate it really gets, 60 (or
 *   the thermal cap), instead of 30, so its rate control budgets each frame
 *   for 60 a second. Only with the tuned settings.
 * - [THREADS]: the connection's write and read threads run at display
 *   priority while the share runs, as the drain thread already does, and go
 *   back to what they were after.
 * - [THERMAL]: Android 10+. As the phone heats up ([caps]): at moderate the
 *   bit rate ceiling comes down, at severe the frame size and frame rate too;
 *   all back once it cools.
 */
internal object MirrorTests {
    /** `hello.features` of a phone with these switches. */
    const val FEATURE = "mirrorTests"
    const val FRAME_RATE = "frameRate60"
    const val THREADS = "threadBoost"
    const val THERMAL = "thermal"

    /** What the computer asked for in `screen.start`. */
    data class Switches(val frameRate60: Boolean = false, val threadBoost: Boolean = false, val thermal: Boolean = false)

    /** What heat takes off the share: a share of the bit rate ceiling, and at most a long side and a frame rate. */
    data class Caps(val rateShare: Double = 1.0, val maxSize: Int? = null, val maxFps: Int? = null) {
        /** A bit rate under these caps, never under [ScreenMirror.Session.MIN_BITRATE] (or what it was, if lower). */
        fun rate(bitrate: Int): Int {
            if (rateShare >= 1.0) return bitrate
            val floor = minOf(bitrate, ScreenMirror.Session.MIN_BITRATE)
            return (bitrate * rateShare).roundToInt().coerceAtLeast(floor)
        }

        fun size(maxSize: Int): Int = this.maxSize?.let { minOf(maxSize, it) } ?: maxSize
    }

    val COOL = Caps()
    val MODERATE = Caps(rateShare = 0.6)
    val SEVERE = Caps(rateShare = 0.4, maxSize = 960, maxFps = 30)

    /** The caps for a PowerManager thermal status. */
    @SuppressLint("InlinedApi")
    fun caps(status: Int): Caps = when {
        status >= PowerManager.THERMAL_STATUS_SEVERE -> SEVERE
        status >= PowerManager.THERMAL_STATUS_MODERATE -> MODERATE
        else -> COOL
    }

    /** MediaFormat.KEY_FRAME_RATE: [maxFps] with [FRAME_RATE] on and the tuned settings, 30 as before otherwise. */
    fun frameRate(on: Boolean, tuned: Boolean, maxFps: Int): Int = if (on && tuned) maxFps else 30

    /** Thermal status changes can be watched (Android 10+). */
    fun canWatchHeat(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= Build.VERSION_CODES.Q

    /** Starts watching the phone's thermal status: [onStatus] now and on each change, on the main thread. Null when it can't. */
    fun watchHeat(context: Context, onStatus: (Int) -> Unit): Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) runCatching { Heat.watch(context, onStatus) }.getOrNull() else null

    fun stopWatchingHeat(context: Context, watch: Any?) {
        if (watch != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) runCatching { Heat.stop(context, watch) }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object Heat {
        fun watch(context: Context, onStatus: (Int) -> Unit): Any? {
            val power = context.getSystemService(PowerManager::class.java) ?: return null
            val listener = PowerManager.OnThermalStatusChangedListener { onStatus(it) }
            power.addThermalStatusListener(listener)
            onStatus(power.currentThermalStatus)
            return listener
        }

        fun stop(context: Context, watch: Any) {
            val listener = watch as? PowerManager.OnThermalStatusChangedListener ?: return
            context.getSystemService(PowerManager::class.java)?.removeThermalStatusListener(listener)
        }
    }
}

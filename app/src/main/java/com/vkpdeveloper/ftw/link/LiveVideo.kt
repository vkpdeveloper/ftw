package com.vkpdeveloper.ftw.link

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager

/**
 * When a live video stream (the screen or the camera) sends a frame and when
 * it skips ahead, so a computer that falls behind catches up instead of
 * building delay.
 *
 * A computer that lists [FEATURE] in its hello acks live video every few
 * kilobytes, so the phone keeps well under a second of video waiting for an
 * ack. Once behind, it drops frames until the computer has caught up, then
 * asks the encoder for one key frame. Older computers ack every megabyte, so
 * for them the 4 MB window and the old rule stay.
 *
 * The bit rate given to [step] is what the encoder runs at now, which
 * [LiveBitrate] may hold under what the computer asked for: the window is
 * time, so it shrinks in bytes with the rate.
 */
internal class LiveVideoGate {
    data class Step(val send: Boolean, val askKey: Boolean)

    private var waitForKey = false
    private var lagging = false
    private var lagSince = 0L
    private var askedAt = 0L
    private var lastKey = 0L
    private var lastKeyAt = 0L

    /** Frames are held back now: behind, or waiting for the key frame it asked for. */
    val held: Boolean
        get() = lagging || waitForKey

    /** A new encoder starts with parameter sets and a key frame of its own. */
    fun reset() {
        waitForKey = false
        lagging = false
    }

    /** [windowMs]: video that may wait, [WINDOW_MS] or less while the person controls the phone ([LiveTargets]). */
    fun step(
        config: Boolean,
        key: Boolean,
        size: Int,
        unacked: Long,
        liveAck: Boolean,
        bitrate: Int,
        nowMs: Long,
        windowMs: Long = WINDOW_MS,
    ): Step {
        if (!liveAck) return legacy(config, key, unacked)
        if (config) return SEND
        val limit = limit(bitrate, lastKey, nowMs - lastKeyAt, windowMs)
        if (!lagging && !waitForKey && unacked > limit) {
            lagging = true
            lagSince = nowMs
        }
        if (lagging) {
            if (unacked > lowMark(limit) && nowMs - lagSince < MAX_LAG_MS) return SKIP
            lagging = false
            if (key) return sent(size, nowMs)
            waitForKey = true
            askedAt = nowMs
            return SKIP_ASK
        }
        if (waitForKey) {
            if (key) {
                waitForKey = false
                return sent(size, nowMs)
            }
            if (nowMs - askedAt < ASK_AGAIN_MS) return SKIP
            askedAt = nowMs
            return SKIP_ASK
        }
        return if (key) sent(size, nowMs) else SEND
    }

    private fun sent(size: Int, nowMs: Long): Step {
        lastKey = size.toLong()
        lastKeyAt = nowMs
        return SEND
    }

    /** The rule from before [FEATURE]: past 4 MB, skip to the next key frame. */
    private fun legacy(config: Boolean, key: Boolean, unacked: Long): Step {
        var ask = false
        if (!config && unacked > LEGACY_MAX) {
            if (!waitForKey) ask = true
            waitForKey = true
        }
        if (config || !waitForKey || key) {
            if (key) waitForKey = false
            return if (ask) SEND_ASK else SEND
        }
        return if (ask) SKIP_ASK else SKIP
    }

    companion object {
        /** `hello.features` of a computer that acks live video every [LIVE_ACK_EVERY] bytes. */
        const val FEATURE = "liveAck"
        const val LIVE_ACK_EVERY = 32L * 1024
        const val LEGACY_MAX = 4L * 1024 * 1024
        /**
         * The least that may wait, whatever the rate: two ack steps. What waits is
         * only known to within one ack step, so less would drop frames on a link
         * that keeps up. At the lowest rate (500 kbit/s) this is about 1 s of
         * video, half of it the ack step.
         */
        const val MIN_LIMIT = 2 * LIVE_ACK_EVERY
        /** How much video may wait for an ack before frames drop. */
        const val WINDOW_MS = 400L
        const val MAX_LAG_MS = 2_000L
        const val ASK_AGAIN_MS = 1_000L

        private val SEND = Step(send = true, askKey = false)
        private val SEND_ASK = Step(send = true, askKey = true)
        private val SKIP = Step(send = false, askKey = false)
        private val SKIP_ASK = Step(send = false, askKey = true)

        /** Bytes [bitrate] bits a second carries in [ms]. */
        fun bytesIn(bitrate: Int, ms: Long): Long = bitrate.coerceAtLeast(0).toLong() / 8 * ms / 1000

        /**
         * Bytes that may wait for an ack: [windowMs] of video at [bitrate] (what the
         * encoder runs at now), at least [MIN_LIMIT]. While the last key frame
         * ([lastKey] bytes, sent [sinceKeyMs] ago) may still be on the way, room for
         * it on top, and as much again or the window, whichever is less (at least
         * [MIN_LIMIT]), so a big key frame never starts a drop by itself. Once it
         * has had time to go ([keyDrainMs]), the room goes too: a key frame from a
         * higher rate does not keep the window wide.
         */
        fun limit(bitrate: Int, lastKey: Long, sinceKeyMs: Long = Long.MAX_VALUE, windowMs: Long = WINDOW_MS): Long {
            val base = maxOf(MIN_LIMIT, bytesIn(bitrate, windowMs))
            val keyRoom = if (lastKey > 0 && sinceKeyMs in 0..keyDrainMs(bitrate, lastKey, windowMs)) {
                lastKey + maxOf(minOf(lastKey, base), MIN_LIMIT)
            } else {
                0L
            }
            return maxOf(base, keyRoom).coerceAtMost(LEGACY_MAX)
        }

        /** How long a key frame of [size] bytes takes at [bitrate], and [windowMs] more; always, for an unknown rate. */
        fun keyDrainMs(bitrate: Int, size: Long, windowMs: Long = WINDOW_MS): Long =
            if (bitrate <= 0) Long.MAX_VALUE else size * 8 * 1000 / bitrate + windowMs

        /** Back under this, the computer has caught up. Above the ack step, so it is always reached. */
        fun lowMark(limit: Long): Long = maxOf(limit / 4, LIVE_ACK_EVERY * 3 / 2)

        /** Whether [unacked] is back under [lowMark] for [bitrate] and [windowMs]: a key frame sent now would go. */
        fun caughtUp(unacked: Long, bitrate: Int, windowMs: Long = WINDOW_MS): Boolean =
            unacked <= lowMark(limit(bitrate, 0, Long.MAX_VALUE, windowMs))
    }
}

/** Key frames the computer asks for, at most one per [gapMs]. */
internal class KeyFrameAsks(private val gapMs: Long = 250) {
    private var last = Long.MIN_VALUE / 2

    @Synchronized
    fun take(nowMs: Long): Boolean {
        if (nowMs - last < gapMs) return false
        last = nowMs
        return true
    }
}

internal object LiveVideo {
    /** Frames the screen encoder takes at most, while a computer controls the phone; desktop screens show 60. */
    const val MAX_FPS = 60

    /** The same while the computer only watches: half the frames to capture, encode and send. */
    const val WATCH_FPS = 30

    /** Frames a second for a share a computer controls ([controlled]) or only watches. */
    fun maxFps(controlled: Boolean): Int = if (controlled) MAX_FPS else WATCH_FPS

    /** Whether [info] encodes [mime] at a variable bit rate (`BITRATE_MODE_VBR`). */
    fun hasVariableRate(info: MediaCodecInfo, mime: String): Boolean =
        info.getCapabilitiesForType(mime)?.encoderCapabilities
            ?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) == true

    private val LEVELS = listOf(
        Triple(CodecProfileLevel.AVCLevel31, 3_600, 108_000),
        Triple(CodecProfileLevel.AVCLevel32, 5_120, 216_000),
        Triple(CodecProfileLevel.AVCLevel4, 8_192, 245_760),
        Triple(CodecProfileLevel.AVCLevel42, 8_704, 522_240),
        Triple(CodecProfileLevel.AVCLevel5, 22_080, 589_824),
        Triple(CodecProfileLevel.AVCLevel51, 36_864, 983_040),
    )

    /** The lowest H.264 level, 3.1 or up, whose frame size and macroblock rate fit [width]×[height] at [fps]. */
    fun avcLevel(width: Int, height: Int, fps: Int): Int {
        val blocks = ((width + 15) / 16).toLong() * ((height + 15) / 16)
        val rate = blocks * fps
        return LEVELS.firstOrNull { (_, frame, perSecond) -> blocks <= frame && rate <= perSecond }?.first
            ?: CodecProfileLevel.AVCLevel52
    }
}

/**
 * Keeps Wi-Fi out of power saving while a screen share or the camera streams,
 * and only then: low latency on Android 10+, high performance otherwise. A
 * screen share lets go while its picture is paused (the computer's window out
 * of sight, or the phone's screen off) or held for its computer to come back,
 * and takes them again when its picture goes on.
 * Android applies the low-latency lock only while ftw itself is in front with
 * the screen on, so while the person works in other apps it does nothing;
 * [RadioAwake] covers that while they control the phone.
 */
internal object LiveWifi {
    private val holders = mutableSetOf<Any>()
    private var locks: List<Pair<Int, WifiManager.WifiLock>> = emptyList()

    val held: Boolean
        @Synchronized get() = locks.any { it.second.isHeld }

    /** The locks held now, for the delay panel: [LOW_LATENCY], [HIGH_PERF]. */
    @Synchronized
    fun heldModes(): List<String> = locks.filter { it.second.isHeld }.map { name(it.first) }

    @Synchronized
    fun hold(context: Context, holder: Any) {
        if (!holders.add(holder) || locks.isNotEmpty()) return
        val wifi = runCatching { context.applicationContext.getSystemService(WifiManager::class.java) }.getOrNull() ?: return
        locks = modes().mapNotNull { mode ->
            runCatching {
                mode to wifi.createWifiLock(mode, "calmos:live").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
        }
    }

    @Synchronized
    fun release(holder: Any) {
        if (!holders.remove(holder) || holders.isNotEmpty()) return
        locks.forEach { (_, lock) -> runCatching { if (lock.isHeld) lock.release() } }
        locks = emptyList()
    }

    @SuppressLint("InlinedApi")
    @Suppress("DEPRECATION")
    fun modes(sdk: Int = Build.VERSION.SDK_INT): List<Int> =
        if (sdk >= Build.VERSION_CODES.Q) {
            listOf(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, WifiManager.WIFI_MODE_FULL_HIGH_PERF)
        } else {
            listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF)
        }

    @SuppressLint("InlinedApi")
    fun name(mode: Int): String = if (mode == WifiManager.WIFI_MODE_FULL_LOW_LATENCY) LOW_LATENCY else HIGH_PERF

    const val LOW_LATENCY = "lowLatency"
    const val HIGH_PERF = "highPerf"

    /**
     * Whether ftw is in front with the screen on, the condition under which
     * Android applies the low-latency lock. Asked only every 2 s, for the
     * delay panel.
     */
    fun inFront(context: Context): Boolean {
        val screenOn = runCatching { context.getSystemService(PowerManager::class.java)?.isInteractive }.getOrNull() ?: true
        if (!screenOn) return false
        val info = ActivityManager.RunningAppProcessInfo()
        return runCatching {
            ActivityManager.getMyMemoryState(info)
            info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        }.getOrDefault(false)
    }
}

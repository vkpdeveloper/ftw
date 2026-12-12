package com.vkpdeveloper.ftw.link

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaCodecInfo.CodecProfileLevel
import android.net.wifi.WifiManager
import android.os.Build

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
 */
internal class LiveVideoGate {
    data class Step(val send: Boolean, val askKey: Boolean)

    private var waitForKey = false
    private var lagging = false
    private var lagSince = 0L
    private var askedAt = 0L
    private var lastKey = 0L

    /** A new encoder starts with parameter sets and a key frame of its own. */
    fun reset() {
        waitForKey = false
        lagging = false
    }

    fun step(config: Boolean, key: Boolean, size: Int, unacked: Long, liveAck: Boolean, bitrate: Int, nowMs: Long): Step {
        if (!liveAck) return legacy(config, key, unacked)
        if (config) return SEND
        val limit = limit(bitrate, lastKey)
        if (!lagging && !waitForKey && unacked > limit) {
            lagging = true
            lagSince = nowMs
        }
        if (lagging) {
            if (unacked > lowMark(limit) && nowMs - lagSince < MAX_LAG_MS) return SKIP
            lagging = false
            if (key) return sent(size)
            waitForKey = true
            askedAt = nowMs
            return SKIP_ASK
        }
        if (waitForKey) {
            if (key) {
                waitForKey = false
                return sent(size)
            }
            if (nowMs - askedAt < ASK_AGAIN_MS) return SKIP
            askedAt = nowMs
            return SKIP_ASK
        }
        return if (key) sent(size) else SEND
    }

    private fun sent(size: Int): Step {
        lastKey = size.toLong()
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
        const val MIN_LIMIT = 128L * 1024
        /** How much video may wait for an ack before frames drop. */
        const val WINDOW_MS = 400L
        const val MAX_LAG_MS = 2_000L
        const val ASK_AGAIN_MS = 1_000L

        private val SEND = Step(send = true, askKey = false)
        private val SEND_ASK = Step(send = true, askKey = true)
        private val SKIP = Step(send = false, askKey = false)
        private val SKIP_ASK = Step(send = false, askKey = true)

        /** Bytes that may wait for an ack: [WINDOW_MS] of video, and room for two key frames like the last one. */
        fun limit(bitrate: Int, lastKey: Long): Long =
            maxOf(MIN_LIMIT, bitrate.toLong() / 8 * WINDOW_MS / 1000, 2 * lastKey).coerceAtMost(LEGACY_MAX)

        /** Back under this, the computer has caught up. Above the ack step, so it is always reached. */
        fun lowMark(limit: Long): Long = maxOf(limit / 4, LIVE_ACK_EVERY * 3 / 2)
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
    /** Frames the screen encoder takes at most; desktop screens show 60. */
    const val MAX_FPS = 60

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
 * and only then: low latency on Android 10+ (while ftw is in front), high
 * performance otherwise.
 */
internal object LiveWifi {
    private val holders = mutableSetOf<Any>()
    private var locks: List<WifiManager.WifiLock> = emptyList()

    val held: Boolean
        @Synchronized get() = locks.any { it.isHeld }

    @Synchronized
    fun hold(context: Context, holder: Any) {
        if (!holders.add(holder) || locks.isNotEmpty()) return
        val wifi = runCatching { context.applicationContext.getSystemService(WifiManager::class.java) }.getOrNull() ?: return
        locks = modes().mapNotNull { mode ->
            runCatching {
                wifi.createWifiLock(mode, "calmos:live").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
        }
    }

    @Synchronized
    fun release(holder: Any) {
        if (!holders.remove(holder) || holders.isNotEmpty()) return
        locks.forEach { lock -> runCatching { if (lock.isHeld) lock.release() } }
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
}

package com.vkpdeveloper.ftw.link

import android.annotation.SuppressLint
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import java.util.Locale

/**
 * The screen share's "low-latency encoder (test)" mode, off unless the
 * computer asks for it (`lowLatency` in `screen.start` or `screen.set`). On
 * top of the usual real-time settings it picks a hardware H.264 encoder over
 * a software one, asks for Android 11's low-latency mode where the encoder
 * says it has it, runs the encoder at the full frame rate where it can, and
 * refreshes the picture a slice at a time (intra refresh) instead of sending
 * big key frames every 2 s where the encoder can. No vendor-only keys.
 *
 * Anything here the encoder refuses falls back to the usual settings
 * ([ScreenMirror]); the reply's `lowLatency` says which ran.
 */
internal object LowLatencyEncoder {
    /** `screen.start` / `screen.set` parameter and reply field. */
    const val PARAM = "lowLatency"

    /** Frames per intra refresh cycle: the whole picture is new within about a second. */
    const val INTRA_REFRESH_FRAMES = 30

    /** With intra refresh, key frames come this far apart, or when asked (`screen.key`, catching up). */
    const val REFRESHED_KEY_SECONDS = 10

    /** One encoder as [MediaCodecList] lists it. [hardware], [softwareOnly], [alias]: Android 10+, null before. */
    data class Candidate(
        val name: String,
        val encoder: Boolean,
        val types: List<String>,
        val hardware: Boolean? = null,
        val softwareOnly: Boolean? = null,
        val alias: Boolean? = null,
    )

    /** What the low-latency mode adds for one encoder. */
    data class Plan(
        /** MediaFormat.KEY_LOW_LATENCY (Android 11+, encoder lists FEATURE_LowLatency; Android documents it for decoders, so few encoders do). */
        val lowLatency: Boolean,
        /** MediaFormat.KEY_OPERATING_RATE, or null when the encoder can't run that fast at this size. */
        val operatingRate: Int?,
        /** MediaFormat.KEY_INTRA_REFRESH_PERIOD in frames, or null without FEATURE_IntraRefresh. */
        val intraRefreshFrames: Int?,
        /** MediaFormat.KEY_I_FRAME_INTERVAL in seconds. */
        val keyFrameSeconds: Int,
    )

    /**
     * The first hardware encoder for [mime], in the order Android lists them
     * (its own preference), or null when there is none and the usual pick stays.
     */
    fun pick(candidates: List<Candidate>, mime: String): String? =
        candidates.firstOrNull { c ->
            c.encoder && c.alias != true && c.types.any { it.equals(mime, ignoreCase = true) } && isHardware(c)
        }?.name

    /** Android 10+ says; before that, the names Android's and vendors' software codecs go by. */
    fun isHardware(c: Candidate): Boolean {
        if (c.hardware != null) return c.hardware && c.softwareOnly != true
        return !softwareName(c.name)
    }

    /** Software codec names before Android 10. */
    fun softwareName(name: String): Boolean {
        val n = name.lowercase(Locale.ROOT)
        if (!n.startsWith("omx.") && !n.startsWith("c2.")) return true
        return n.startsWith("omx.google.") ||
            n.startsWith("omx.ffmpeg.") ||
            n.startsWith("c2.android.") ||
            n.startsWith("c2.google.") ||
            (n.startsWith("omx.sec.") && n.contains(".sw."))
    }

    /**
     * What to add for an encoder on Android [sdk]: [lowLatencyFeature] and
     * [intraRefreshFeature] are what the encoder lists, [rateFits] whether it
     * handles the frame size at [fps]. [keySeconds]: the usual key frame
     * interval for this share, kept when the encoder has no intra refresh.
     */
    fun plan(
        sdk: Int,
        lowLatencyFeature: Boolean,
        intraRefreshFeature: Boolean,
        rateFits: Boolean,
        fps: Int,
        keySeconds: Int = ScreenMirror.KEY_FRAME_SECONDS,
    ): Plan {
        val refresh = intraRefreshFeature && sdk >= Build.VERSION_CODES.N
        return Plan(
            lowLatency = lowLatencyFeature && sdk >= Build.VERSION_CODES.R,
            operatingRate = fps.takeIf { rateFits && sdk >= Build.VERSION_CODES.M },
            intraRefreshFrames = INTRA_REFRESH_FRAMES.takeIf { refresh },
            keyFrameSeconds = if (refresh) REFRESHED_KEY_SECONDS else keySeconds,
        )
    }

    /** The MediaFormat keys [plan] sets, Int or Float as Android reads them. KEY_LOW_LATENCY only comes from [plan] on Android 11+. */
    @SuppressLint("InlinedApi")
    fun entries(plan: Plan): Map<String, Number> = buildMap<String, Number> {
        if (plan.lowLatency) put(MediaFormat.KEY_LOW_LATENCY, 1)
        plan.operatingRate?.let { put(MediaFormat.KEY_OPERATING_RATE, it.toFloat()) }
        plan.intraRefreshFrames?.let { put(MediaFormat.KEY_INTRA_REFRESH_PERIOD, it) }
        put(MediaFormat.KEY_I_FRAME_INTERVAL, plan.keyFrameSeconds)
    }

    fun apply(format: MediaFormat, plan: Plan) {
        for ((key, value) in entries(plan)) {
            when (value) {
                is Float -> format.setFloat(key, value)
                else -> format.setInteger(key, value.toInt())
            }
        }
    }

    /** The encoders on this phone, listed once; empty when Android won't list them. */
    val installed: List<Candidate> by lazy { candidates() }

    private fun candidates(): List<Candidate> = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.map { info ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Candidate(info.name, info.isEncoder, info.supportedTypes.toList(), info.isHardwareAccelerated, info.isSoftwareOnly, info.isAlias)
            } else {
                Candidate(info.name, info.isEncoder, info.supportedTypes.toList())
            }
        }
    }.getOrDefault(emptyList())

    /** [plan] for one encoder, from what it lists for [mime] at [width]×[height]. */
    fun planFor(info: MediaCodecInfo, mime: String, width: Int, height: Int, fps: Int, keySeconds: Int = ScreenMirror.KEY_FRAME_SECONDS): Plan {
        val caps = info.getCapabilitiesForType(mime)
        val lowLatency = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            runCatching { caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency) }.getOrDefault(false)
        val refresh = runCatching { caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_IntraRefresh) }.getOrDefault(false)
        val rate = runCatching { caps.videoCapabilities?.areSizeAndRateSupported(width, height, fps.toDouble()) == true }.getOrDefault(false)
        return plan(Build.VERSION.SDK_INT, lowLatency, refresh, rate, fps, keySeconds)
    }
}

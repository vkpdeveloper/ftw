package com.vkpdeveloper.ftw.link

import android.app.Application
import android.media.MediaFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LowLatencyEncoderTest {
    private val avc = MediaFormat.MIMETYPE_VIDEO_AVC
    private fun enc(name: String, hardware: Boolean? = null, softwareOnly: Boolean? = null, alias: Boolean? = null, types: List<String> = listOf(avc)) =
        LowLatencyEncoder.Candidate(name, encoder = true, types = types, hardware = hardware, softwareOnly = softwareOnly, alias = alias)

    @Test
    fun `Android 10 and up picks the first hardware encoder Android lists`() {
        val list = listOf(
            enc("c2.android.avc.encoder", hardware = false, softwareOnly = true),
            enc("c2.qti.avc.encoder", hardware = true, softwareOnly = false),
            enc("c2.exynos.h264.encoder", hardware = true, softwareOnly = false),
        )
        assertEquals("c2.qti.avc.encoder", LowLatencyEncoder.pick(list, avc))
    }

    @Test
    fun `aliases, decoders, other types and software only encoders are passed over`() {
        val list = listOf(
            enc("c2.qti.avc.encoder.alias", hardware = true, softwareOnly = false, alias = true),
            LowLatencyEncoder.Candidate("c2.qti.avc.decoder", encoder = false, types = listOf(avc), hardware = true, softwareOnly = false),
            enc("c2.qti.hevc.encoder", hardware = true, softwareOnly = false, types = listOf(MediaFormat.MIMETYPE_VIDEO_HEVC)),
            enc("c2.vendor.odd.encoder", hardware = true, softwareOnly = true),
            enc("c2.mtk.avc.encoder", hardware = true, softwareOnly = false),
        )
        assertEquals("c2.mtk.avc.encoder", LowLatencyEncoder.pick(list, avc))
    }

    @Test
    fun `with only software encoders there is no pick and the usual one stays`() {
        val list = listOf(enc("c2.android.avc.encoder", hardware = false, softwareOnly = true), enc("OMX.google.h264.encoder"))
        assertNull(LowLatencyEncoder.pick(list, avc))
        assertNull(LowLatencyEncoder.pick(emptyList(), avc))
    }

    @Test
    fun `before Android 10 software encoders are known by name`() {
        assertTrue(LowLatencyEncoder.softwareName("OMX.google.h264.encoder"))
        assertTrue(LowLatencyEncoder.softwareName("c2.android.avc.encoder"))
        assertTrue(LowLatencyEncoder.softwareName("OMX.SEC.avc.sw.enc"))
        assertTrue(LowLatencyEncoder.softwareName("some.ffmpeg.encoder"))
        assertFalse(LowLatencyEncoder.softwareName("OMX.qcom.video.encoder.avc"))
        assertFalse(LowLatencyEncoder.softwareName("OMX.Exynos.AVC.Encoder"))
        assertEquals("OMX.qcom.video.encoder.avc", LowLatencyEncoder.pick(listOf(enc("OMX.google.h264.encoder"), enc("OMX.qcom.video.encoder.avc")), avc))
    }

    @Test
    fun `everything the encoder has on Android 11`() {
        val plan = LowLatencyEncoder.plan(sdk = 30, lowLatencyFeature = true, intraRefreshFeature = true, rateFits = true, fps = 60)
        assertEquals(
            mapOf(
                MediaFormat.KEY_LOW_LATENCY to 1,
                MediaFormat.KEY_OPERATING_RATE to 60f,
                MediaFormat.KEY_INTRA_REFRESH_PERIOD to LowLatencyEncoder.INTRA_REFRESH_FRAMES,
                MediaFormat.KEY_I_FRAME_INTERVAL to LowLatencyEncoder.REFRESHED_KEY_SECONDS,
            ),
            LowLatencyEncoder.entries(plan),
        )
    }

    @Test
    fun `low latency mode is asked for only on Android 11 and only when the encoder lists it`() {
        assertFalse(LowLatencyEncoder.plan(29, lowLatencyFeature = true, intraRefreshFeature = false, rateFits = true, fps = 60).lowLatency)
        assertFalse(LowLatencyEncoder.plan(34, lowLatencyFeature = false, intraRefreshFeature = false, rateFits = true, fps = 60).lowLatency)
        assertTrue(LowLatencyEncoder.plan(34, lowLatencyFeature = true, intraRefreshFeature = false, rateFits = true, fps = 60).lowLatency)
    }

    @Test
    fun `no operating rate when the encoder can't run that fast at this size`() {
        val plan = LowLatencyEncoder.plan(33, lowLatencyFeature = false, intraRefreshFeature = false, rateFits = false, fps = 60)
        assertNull(plan.operatingRate)
        assertFalse(MediaFormat.KEY_OPERATING_RATE in LowLatencyEncoder.entries(plan))
    }

    @Test
    fun `without intra refresh key frames stay every 2 s as before`() {
        val plan = LowLatencyEncoder.plan(33, lowLatencyFeature = false, intraRefreshFeature = false, rateFits = true, fps = 60)
        assertNull(plan.intraRefreshFrames)
        assertEquals(ScreenMirror.KEY_FRAME_SECONDS, plan.keyFrameSeconds)
        assertEquals(
            mapOf(MediaFormat.KEY_OPERATING_RATE to 60f, MediaFormat.KEY_I_FRAME_INTERVAL to ScreenMirror.KEY_FRAME_SECONDS),
            LowLatencyEncoder.entries(plan),
        )
    }

    @Test
    fun `without intra refresh the share's own key frame interval stays`() {
        val asks = ScreenMirror.Session.keyFrameSeconds(asksForKeys = true)
        val plan = LowLatencyEncoder.plan(33, lowLatencyFeature = false, intraRefreshFeature = false, rateFits = true, fps = 60, keySeconds = asks)
        assertEquals(asks, plan.keyFrameSeconds)
        val refreshed = LowLatencyEncoder.plan(33, lowLatencyFeature = false, intraRefreshFeature = true, rateFits = true, fps = 60, keySeconds = asks)
        assertEquals(LowLatencyEncoder.REFRESHED_KEY_SECONDS, refreshed.keyFrameSeconds)
    }

    @Test
    fun `the plan lands on a MediaFormat with the types Android reads`() {
        val format = MediaFormat.createVideoFormat(avc, 576, 1280)
        LowLatencyEncoder.apply(format, LowLatencyEncoder.plan(30, lowLatencyFeature = true, intraRefreshFeature = true, rateFits = true, fps = 60))
        assertEquals(1, format.getInteger(MediaFormat.KEY_LOW_LATENCY))
        assertEquals(60f, format.getFloat(MediaFormat.KEY_OPERATING_RATE), 0f)
        assertEquals(LowLatencyEncoder.INTRA_REFRESH_FRAMES, format.getInteger(MediaFormat.KEY_INTRA_REFRESH_PERIOD))
        assertEquals(LowLatencyEncoder.REFRESHED_KEY_SECONDS, format.getInteger(MediaFormat.KEY_I_FRAME_INTERVAL))
    }
}

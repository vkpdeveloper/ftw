package com.vkpdeveloper.ftw.link

import android.app.Application
import android.media.AudioManager
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PhoneHeadsetTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun start(vararg pairs: Pair<String, Any>) = JSONObject().put("t", PhoneHeadset.START).put("id", 1).apply { pairs.forEach { (k, v) -> put(k, v) } }

    @Test
    fun `plays only 48 kHz stereo 16-bit PCM`() {
        assertTrue(HeadsetFormat.accepts(start("stream" to 3, "codec" to "pcm", "bits" to 16, "rate" to 48_000, "channels" to 2)))
        assertFalse(HeadsetFormat.accepts(start("stream" to 3, "codec" to "opus")))
        assertFalse(HeadsetFormat.accepts(start("stream" to 3, "rate" to 44_100)))
        assertFalse(HeadsetFormat.accepts(start("stream" to 3, "channels" to 1)))
        assertFalse(HeadsetFormat.accepts(start("codec" to "pcm")))
    }

    @Test
    fun `a call is any mode but normal`() {
        assertFalse(HeadsetCalls.calling(AudioManager.MODE_NORMAL))
        assertTrue(HeadsetCalls.calling(AudioManager.MODE_RINGTONE))
        assertTrue(HeadsetCalls.calling(AudioManager.MODE_IN_CALL))
        assertTrue(HeadsetCalls.calling(AudioManager.MODE_IN_COMMUNICATION))
        assertFalse(HeadsetCalls.calling(AudioManager.MODE_INVALID))
    }

    @Test
    fun `about 120 ms is kept to play`() {
        assertEquals(23_040, PhoneHeadset.BUFFER_BYTES)
    }

    @Test
    fun `a computer can't play here until turned on`() {
        val access = LinkPermissions.accessFor(PhoneHeadset.START)
        assertEquals(PhoneHeadset.ACCESS, access?.key)
        assertEquals(access, LinkPermissions.accessFor(PhoneHeadset.STOP))
        assertEquals(listOf(PhoneHeadset.ACCESS), LinkPermissions.all.filter { PhoneHeadset.FEATURE in it.features }.map { it.key })
        assertFalse(LinkPermissions.isOn(context, "new-computer", access!!))
        assertFalse(LinkPermissions.allows(context, "new-computer", PhoneHeadset.START))
    }

    @Test
    fun `no computer can play here while none is connected`() {
        assertTrue(PhoneHeadset.eligible(context).isEmpty())
        assertEquals(PhoneHeadset.State.Off, PhoneHeadset.state.value)
    }
}

package com.vkpdeveloper.ftw.assistant

import android.app.Application
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class OnDeviceSpeechTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `the last language pack answer is used however old, only for that language`() {
        assertNull(OnDeviceSpeech.cached(context, "en-IN"))
        OnDeviceSpeech.remember(context, "en-IN", installed = true)
        assertEquals(true, OnDeviceSpeech.cached(context, "en-IN"))
        assertNull(OnDeviceSpeech.cached(context, "hi-IN"))

        OnDeviceSpeech.remember(context, "en-IN", installed = false)
        assertEquals(false, OnDeviceSpeech.cached(context, "en-IN"))
    }

    @Test
    fun `one check answers everyone, and one that fails or hangs is not taken for a no`() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        val answers = mutableListOf<Boolean>()
        OnDeviceSpeech.warm(context)
        val asked = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
        OnDeviceSpeech.choose(context, OnDeviceSpeech.language()) { answers += it }
        assertSame(asked, ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        shadowOf(asked).triggerSupportError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(false), answers)
        assertNull(OnDeviceSpeech.cached(context))

        OnDeviceSpeech.choose(context, OnDeviceSpeech.language()) { answers += it }
        val hung = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertEquals(listOf(false, false), answers)
        assertNull(OnDeviceSpeech.cached(context))
        assertTrue(shadowOf(hung).isDestroyed)
    }

    @Test
    fun `one failed listen is a hiccup, two in a row or a missing language are not`() {
        fun installed() = OnDeviceSpeech.cached(context, "en-IN")
        OnDeviceSpeech.worked()
        OnDeviceSpeech.remember(context, "en-IN", installed = true)
        OnDeviceSpeech.failed(context, "en-IN", sure = false)
        OnDeviceSpeech.worked()
        OnDeviceSpeech.failed(context, "en-IN", sure = false)
        assertEquals(true, installed())
        OnDeviceSpeech.failed(context, "en-IN", sure = false)
        assertEquals(false, installed())

        OnDeviceSpeech.remember(context, "en-IN", installed = true)
        OnDeviceSpeech.failed(context, "en-IN", sure = true)
        assertEquals(false, installed())
    }

    @Test
    fun `a no is looked at again after a day, a yes never`() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        val tomorrow = System.currentTimeMillis() + 25 * 60 * 60_000L
        OnDeviceSpeech.remember(context, OnDeviceSpeech.language(), installed = true)
        OnDeviceSpeech.refresh(context, tomorrow)
        assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer())

        OnDeviceSpeech.remember(context, OnDeviceSpeech.language(), installed = false)
        OnDeviceSpeech.refresh(context)
        assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        OnDeviceSpeech.refresh(context, tomorrow)
        assertNotNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
    }

    @Test
    fun `regional preferences don't hide the language from the recognizer`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("en-IN-u-fw-mon-mu-celsius"))
            assertEquals("en-IN", OnDeviceSpeech.language())
            Locale.setDefault(Locale.forLanguageTag("zh-Hans-CN"))
            assertEquals("zh-Hans-CN", OnDeviceSpeech.language())
        } finally {
            Locale.setDefault(before)
        }
    }
}

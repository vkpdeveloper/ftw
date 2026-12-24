package com.vkpdeveloper.ftw.chatgpt.voice

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.assistant.OnDeviceSpeech
import com.vkpdeveloper.ftw.assistant.triggerOnBeginningOfSpeech
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class AndroidSpeechEngineTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val language = OnDeviceSpeech.language()
    private val engine = AndroidSpeechEngine(context)
    private val latest get() = ShadowSpeechRecognizer.getLatestSpeechRecognizer()

    @Before
    fun onDevice() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        OnDeviceSpeech.worked()
    }

    /** Also ends any check still under way, which would answer for the next test. */
    @After
    fun settle() {
        engine.destroy()
        pass(6_000)
    }

    @Test
    fun `an error that can pass doesn't give up on speech on the phone`() {
        OnDeviceSpeech.remember(context, language, installed = true)
        listen()
        val onPhone = latest
        shadowOf(onPhone).triggerOnError(SpeechRecognizer.ERROR_SERVER)
        pass(0)
        assertNotSame("this time the other service takes over", onPhone, latest)
        assertEquals(true, OnDeviceSpeech.cached(context, language))
    }

    @Test
    fun `hearing a sound doesn't count as working, words do`() {
        OnDeviceSpeech.remember(context, language, installed = true)
        // A new dictation each time: one that failed stays with the other service.
        fun failAfter(heard: (ShadowSpeechRecognizer) -> Unit) {
            val dictation = AndroidSpeechEngine(context)
            listen(dictation)
            shadowOf(latest).let { heard(it); it.triggerOnError(SpeechRecognizer.ERROR_SERVER) }
            dictation.destroy()
            pass(0)
        }
        val words = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("call")) }
        failAfter { it.triggerOnPartialResults(words) }
        failAfter { it.triggerOnPartialResults(words) }
        assertEquals(true, OnDeviceSpeech.cached(context, language))
        failAfter { it.triggerOnBeginningOfSpeech() }
        assertEquals("the second in a row", false, OnDeviceSpeech.cached(context, language))
    }

    @Test
    fun `a missing language does`() {
        OnDeviceSpeech.remember(context, language, installed = true)
        listen()
        shadowOf(latest).triggerOnError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        assertEquals(false, OnDeviceSpeech.cached(context, language))
    }

    @Test
    fun `an old no is looked at again when dictation ends`() {
        val old = System.currentTimeMillis() - 25 * 60 * 60_000L
        context.getSharedPreferences("com.vkpdeveloper.ftw", 0).edit()
            .putString("ASSISTANT_ON_DEVICE_SPEECH", "$language|$old|0").commit()
        listen()
        val dictating = latest
        pass(1_000)
        assertEquals("not while it listens", dictating, latest)
        engine.destroy()
        assertNotSame("a new check", dictating, latest)
    }

    private fun listen(engine: AndroidSpeechEngine = this.engine) {
        engine.listen(object : SpeechEvents {
            override fun onLevel(rmsdB: Float) = Unit
            override fun onPartial(text: String) = Unit
            override fun onWords(text: String) = Unit
            override fun onError(error: Int) = Unit
        })
        pass(0)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
}

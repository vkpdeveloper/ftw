package com.vkpdeveloper.ftw.assistant

import android.app.Application
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowTextToSpeech

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PhoneVoiceTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val audio = context.getSystemService(AudioManager::class.java)
    private var takenOver = 0
    private val voice = PhoneVoice(context) { takenOver++ }
    private val engine = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
    private var done = 0
    /** What it reported the last time: whether the words were spoken. */
    private var spoken: Boolean? = null

    @Before
    fun volume() = audio.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)

    @After
    fun release() = voice.release()

    @Test
    fun `it says the words, then lets go of the sound`() {
        start()
        say("Call Mom?")
        assertTrue("other sound is paused", shadowOf(audio).lastAudioFocusRequest != null)
        pass(1_000)
        assertEquals("Call Mom?", engine.lastSpokenText)
        assertEquals(1, done)
        assertEquals(true, spoken)
        assertTrue("silent before the microphone opens", engine.isStopped)
        assertTrue("other sound comes back", shadowOf(audio).lastAbandonedAudioFocusRequest != null)
    }

    @Test
    fun `words said before the engine is up wait for it`() {
        say("Hello.")
        pass(1_000)
        assertEquals(0, done)
        start()
        pass(1_000)
        assertEquals("Hello.", engine.lastSpokenText)
        assertEquals(1, done)
    }

    @Test
    fun `a phone without a voice carries on in silence`() {
        engine.onInitListener.onInit(TextToSpeech.ERROR)
        say("Hello.")
        assertEquals(1, done)
    }

    @Test
    fun `words nobody can have heard are reported as not spoken`() {
        val silences = listOf<Pair<String, () -> Unit>>(
            "volume down" to { audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0); say("Hello.") },
            "no voice for the language" to { say("माँ को कॉल करूँ?") },
            "the sound is refused" to {
                shadowOf(audio).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
                say("Hello.")
            },
            "the voice breaks" to {
                say("Hello.")
                engine.utteranceProgressListener.onStart("assistant-0")
                engine.utteranceProgressListener.onError("assistant-0", TextToSpeech.ERROR_NOT_INSTALLED_YET)
            },
        )
        start()
        silences.forEach { (why, act) ->
            volume()
            shadowOf(audio).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            act()
            pass(1_000)
            assertEquals(why, false, spoken)
        }
    }

    @Test
    fun `an engine that never comes up is given up on`() {
        say("Hello.")
        pass(4_000)
        assertEquals(1, done)
        assertNull(engine.lastSpokenText)
    }

    @Test
    @Config(shadows = [StuckEngine::class])
    fun `an engine that never says it is done is given up on`() {
        start()
        say("Hello.")
        pass(3_500)
        assertEquals(1, done)
        assertEquals("nothing came out of it", false, spoken)
    }

    @Test
    fun `nothing happens after it was stopped`() {
        start()
        say("Hello.")
        voice.stop()
        assertTrue(engine.isStopped)
        pass(60_000)
        assertEquals(0, done)
    }

    @Test
    fun `new words replace old ones and only they report back`() {
        start()
        var first = 0
        voice.speak("One.") { first++ }
        say("Two.")
        pass(5_000)
        assertEquals(0, first)
        assertEquals(1, done)
    }

    @Test
    fun `muted, or with nothing sayable, it is over at once`() {
        start()
        say("👍")
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        say("Hello.")
        assertEquals(2, done)
        assertNull(engine.lastSpokenText)
    }

    @Test
    @Config(shadows = [StuckEngine::class])
    fun `a ringing phone takes over`() {
        start()
        say("Hello.")
        shadowOf(audio).lastAudioFocusRequest.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(1, takenOver)
    }

    @Test
    fun `hindi is read by a hindi voice, or not at all`() {
        start()
        say("क्या मैं माँ को कॉल करूँ?")
        pass(1_000)
        assertNull("this phone has no voice for it", engine.lastSpokenText)
        assertEquals(1, done)

        ShadowTextToSpeech.addLanguageAvailability(Locale.forLanguageTag("hi"))
        say("क्या मैं माँ को कॉल करूँ?")
        pass(1_000)
        assertEquals("hi", engine.currentLanguage.language)
        assertEquals(2, done)
    }

    @Test
    fun `it says what a person would say`() {
        assertEquals(
            "Titanoboa was about 13 meters long. (nature.com).",
            PhoneVoice.plainWords(
                "**Titanoboa** was about *13 meters* long. ([nature.com](https://www.nature.com/articles/x?utm=1))",
            ),
        )
        assertEquals("Milk. Eggs. Bread.", PhoneVoice.plainWords("- Milk\n- Eggs\n- Bread"))
        assertEquals("-5°C in Leh, wear a coat!", PhoneVoice.plainWords("-5°C in Leh, wear a coat! 🧥"))
        assertEquals("See example.com for more.", PhoneVoice.plainWords("See https://www.example.com/a/b?c=d for more."))
        assertEquals("", PhoneVoice.plainWords("🎉"))
    }

    @Test
    fun `scripts name their language`() {
        assertEquals("hi", PhoneVoice.scriptLanguage("माँ को कॉल करूँ?"))
        assertEquals("ja", PhoneVoice.scriptLanguage("母に電話しますか"))
        assertEquals("zh", PhoneVoice.scriptLanguage("给妈妈打电话"))
        assertNull("one foreign name doesn't change the voice", PhoneVoice.scriptLanguage("Do you want me to call माँ?"))
        assertNull(PhoneVoice.scriptLanguage("12:30"))
    }

    private fun start() = engine.onInitListener.onInit(TextToSpeech.SUCCESS)

    private fun say(text: String) {
        spoken = null
        voice.speak(text) {
            done++
            spoken = it
        }
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Takes the words and is never heard from again. */
    @Implements(TextToSpeech::class)
    class StuckEngine : ShadowTextToSpeech() {
        @Implementation
        override fun speak(text: CharSequence, queueMode: Int, params: Bundle?, utteranceId: String?): Int = TextToSpeech.SUCCESS
    }
}

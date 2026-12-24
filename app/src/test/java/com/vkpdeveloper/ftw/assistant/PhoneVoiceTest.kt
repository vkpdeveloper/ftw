package com.vkpdeveloper.ftw.assistant

import android.app.Application
import android.media.AudioManager
import android.os.Bundle
import android.os.LocaleList
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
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
    private var phoneOnly = false
    private val voice = PhoneVoice(context, onTakenOver = { takenOver++ }, phoneOnly = { phoneOnly })
    private val phoneEngine = ShadowTextToSpeech.getLastTextToSpeechInstance()
    private val engine = shadowOf(phoneEngine)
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
    fun `the user's own languages keep their voice, even when another shares the script`() {
        val before = LocaleList.getDefault()
        listOf("ru", "hi", "ar", "uk").forEach { ShadowTextToSpeech.addLanguageAvailability(Locale.forLanguageTag(it)) }
        start()
        try {
            val texts = mapOf(
                "uk-UA" to "Поставити будильник на сьому?",
                "bg-BG" to "Да настроя ли аларма за седем?",
                "sr-RS" to "Да подесим аларм за седам?",
                "mr-IN" to "सात वाजताचा गजर लावू का?",
                "ne-NP" to "सात बजेको अलार्म लगाऊँ?",
                "ur-PK" to "سات بجے کا الارم لگاؤں؟",
                "fa-IR" to "زنگ ساعت هفت را بگذارم؟",
            )
            texts.forEach { (language, text) ->
                Locale.setDefault(Locale.forLanguageTag(language))
                val voiceBefore = engine.currentLanguage
                say(text)
                pass(1_000)
                assertEquals(language, true, spoken)
                assertEquals("$language keeps the voice it has", voiceBefore, engine.currentLanguage)
            }

            LocaleList.setDefault(LocaleList.forLanguageTags("en-US,uk-UA"))
            say("Поставити будильник на сьому?")
            pass(1_000)
            assertEquals("uk", engine.currentLanguage.language)

            LocaleList.setDefault(LocaleList.forLanguageTags("en-US"))
            say("Поставить будильник на семь?")
            pass(1_000)
            assertEquals("ru", engine.currentLanguage.language)
        } finally {
            LocaleList.setDefault(before)
        }
    }

    @Test
    fun `when nothing may leave the phone, a voice that needs a server is swapped or silent`() {
        val online = engineVoice("en-us-network", online = true)
        val local = engineVoice("en-us-local", online = false)
        phoneEngine.voice = online
        start()
        say("Hello.")
        pass(1_000)
        assertEquals(online, engine.currentVoice)

        phoneOnly = true
        say("Hello.")
        pass(1_000)
        assertEquals("no voice on the phone", false, spoken)

        ShadowTextToSpeech.addVoice(online)
        ShadowTextToSpeech.addVoice(local)
        say("Hello.")
        pass(1_000)
        assertEquals(true, spoken)
        assertEquals(local, engine.currentVoice)
    }

    @Test
    @Config(shadows = [StubbornEngine::class])
    fun `when nothing may leave the phone and the voice can't be swapped, it stays silent`() {
        phoneOnly = true
        val online = engineVoice("en-us-network", online = true)
        ShadowTextToSpeech.addVoice(online)
        ShadowTextToSpeech.addVoice(engineVoice("en-us-local", online = false))
        start()
        say("Hello.")
        pass(1_000)
        assertEquals("nobody knows which voice it is", false, spoken)

        StubbornEngine.current = online
        say("Hello.")
        pass(1_000)
        assertEquals(false, spoken)
        assertNull(engine.lastSpokenText)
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
        assertEquals("Two steps: Boil water. Add rice.", PhoneVoice.plainWords("Two steps:\n\n1. Boil water\n2. Add rice"))
        assertEquals("2 * 3 is 6, and 4*2 is 8. Open snake_case now, not the old one.", PhoneVoice.plainWords("2 * 3 is 6, and 4*2 is 8. Open `snake_case` now, not the ~~old~~ one."))
        val long = PhoneVoice.plainWords("This is one sentence of many. ".repeat(40))
        assertTrue(long.length < 440 && long.endsWith("many. The rest is on the screen."))
        assertTrue("sentences without spaces between them", PhoneVoice.plainWords("今日は晴れです。".repeat(80)).startsWith("今日は晴れです。"))
        assertTrue("words without spaces or an end", PhoneVoice.plainWords("วันนี้อากาศดี".repeat(40)).startsWith("วันนี้อากาศดี".repeat(10)))
    }

    @Test
    fun `scripts name their language`() {
        fun language(text: String) = PhoneVoice.foreignScript(text)?.let(PhoneVoice::reader)?.language
        assertEquals("hi", language("माँ को कॉल करूँ?"))
        assertEquals("ja", language("母に電話しますか"))
        assertEquals("zh", language("给妈妈打电话"))
        assertNull("one foreign name doesn't change the voice", language("Do you want me to call माँ?"))
        assertNull(language("12:30"))
    }

    private fun engineVoice(name: String, online: Boolean) =
        Voice(name, Locale.US, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, online, emptySet())

    private fun start() = engine.onInitListener.onInit(TextToSpeech.SUCCESS)

    private fun say(text: String) {
        spoken = null
        voice.speak(text) {
            done++
            spoken = it
        }
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Has a voice of its own and refuses every other. */
    @Implements(TextToSpeech::class)
    class StubbornEngine : ShadowTextToSpeech() {
        @Implementation
        override fun getVoice(): Voice? = current

        @Implementation
        override fun setVoice(voice: Voice): Int = TextToSpeech.ERROR

        companion object {
            var current: Voice? = null
        }
    }

    /** Takes the words and is never heard from again. */
    @Implements(TextToSpeech::class)
    class StuckEngine : ShadowTextToSpeech() {
        @Implementation
        override fun speak(text: CharSequence, queueMode: Int, params: Bundle?, utteranceId: String?): Int = TextToSpeech.SUCCESS
    }
}

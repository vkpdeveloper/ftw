package com.vkpdeveloper.ftw.assistant

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class PhoneEarTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val audio = shadowOf(context.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val events = RecordedEvents()
    private val ear = PhoneEar(context, scope)
    private val noHints = AssistantTools.SpeechHints(emptyList(), emptyList())

    @Before
    fun phoneWithSpeech() {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false)
        val service = ComponentName("com.google.android.tts", "com.google.android.tts.Recognition")
        val packages = shadowOf(context.packageManager)
        packages.addServiceIfNotPresent(service)
        packages.addIntentFilterForService(service, IntentFilter(RecognitionService.SERVICE_INTERFACE))
    }

    @After
    fun tearDown() = scope.cancel()

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun listen(answering: Boolean = false): ShadowSpeechRecognizer {
        ear.listen(noHints, answering, events)
        idle()
        return shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    }

    private fun words(vararg text: String) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(*text))
    }

    private val soundHeld get() =
        audio.lastAudioFocusRequest != null && audio.lastAbandonedAudioFocusRequest == null

    @Test
    fun `pause lengths reach the recognizer as Int, which is all Google's reads`() {
        val extras = checkNotNull(listen().lastRecognizerIntent.extras)
        // Counted from when the microphone opens, so it must leave time to think before talking.
        assertEquals(8_000, extras.getInt(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS))
        assertEquals(1_500, extras.getInt(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS))
    }

    @Test
    fun `music pauses for the listen and is let go once it was heard`() {
        val recognizer = listen()
        assertEquals(
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE,
            audio.lastAudioFocusRequest.audioFocusRequest.focusGain,
        )
        recognizer.triggerOnReadyForSpeech(Bundle())
        recognizer.triggerOnPartialResults(words("call mom"))
        assertEquals(true, soundHeld)
        recognizer.triggerOnResults(words("call mom"))
        idle()
        assertEquals(listOf("ready", "partial call mom", "heard call mom"), events.log)
        assertEquals("the loop keeps it paused from here", false, soundHeld)
    }

    @Test
    fun `music comes back at once after silence, a problem, a cancel or a closed screen`() {
        val endings = listOf<Pair<String, (ShadowSpeechRecognizer) -> Unit>>(
            "silence" to { it.triggerOnReadyForSpeech(Bundle()); it.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH) },
            "problem" to { it.triggerOnError(SpeechRecognizer.ERROR_AUDIO) },
            "cancel" to { ear.cancel() },
            "closed screen" to { scope.cancel() },
        )
        for ((name, end) in endings) {
            val recognizer = listen()
            assertNotNull(name, audio.lastAudioFocusRequest)
            assertNull(name, audio.lastAbandonedAudioFocusRequest)
            end(recognizer)
            idle()
            assertNotNull(name, audio.lastAbandonedAudioFocusRequest)
            resetSound()
        }
    }

    @Test
    fun `speech on the phone that hears talking but never words is given up`() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        val language = OnDeviceSpeech.language()
        OnDeviceSpeech.worked()
        OnDeviceSpeech.remember(context, language, installed = true)
        repeat(2) { time ->
            assertEquals("before listen ${time + 1}", true, OnDeviceSpeech.cached(context, language))
            val recognizer = listen()
            recognizer.triggerOnReadyForSpeech(Bundle())
            recognizer.triggerOnBeginningOfSpeech()
            recognizer.triggerOnError(SpeechRecognizer.ERROR_SERVER)
            idle()
        }
        assertEquals(false, OnDeviceSpeech.cached(context, language))
    }

    /** The shadow only remembers the last give-back, so forget it between endings. */
    private fun resetSound() {
        val field = audio.javaClass.getDeclaredField("lastAbandonedAudioFocusRequest").apply { isAccessible = true }
        field.set(audio, null)
    }

    @Test
    fun `a phone whose only recognizer is CalmOS's own has no speech`() {
        val packages = shadowOf(context.packageManager)
        packages.removeService(ComponentName("com.google.android.tts", "com.google.android.tts.Recognition"))
        val ours = ComponentName("com.vkpdeveloper.ftw.debug", FtwRecognitionService::class.java.name)
        packages.addServiceIfNotPresent(ours)
        packages.addIntentFilterForService(ours, IntentFilter(RecognitionService.SERVICE_INTERFACE))
        assertEquals(false, ear.canListen)
    }

    @Test
    fun `a scripted conversation plays line by line, then again from the top`() {
        val script = File(context.filesDir, "assistant_voice_demo")
        try {
            script.writeText("okay call mom\n\nyes\n")
            ear.listen(noHints, false, events)
            idle(6_000)
            assertEquals("ready", events.log.first())
            assertEquals(listOf("partial okay call mom", "end", "heard okay call mom"), events.log.takeLast(3))

            events.log.clear()
            ear.listen(noHints, true, events)
            idle(10_000)
            assertEquals(listOf("ready", "silence"), events.log)

            events.log.clear()
            ear.listen(noHints, true, events)
            idle(6_000)
            assertEquals(listOf("ready", "partial yes", "end", "heard yes"), events.log)

            events.log.clear()
            script.writeText("open maps\n")
            script.setLastModified(script.lastModified() + 5_000)
            ear.listen(noHints, false, events)
            idle(6_000)
            assertEquals("heard open maps", events.log.last())
        } finally {
            script.delete()
        }
    }
}

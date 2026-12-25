package com.vkpdeveloper.ftw.assistant

import android.app.Application
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowTextToSpeech

/** The session's own questions, spoken by the phone's voice: when may the microphone open? */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, shadows = [AssistantQuestionTest.Engine::class])
class AssistantQuestionTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(Job() + Dispatchers.Main.immediate)
    private val voice = PhoneVoice(context)
    private val engine: Engine = Shadow.extract(ShadowTextToSpeech.getLastTextToSpeechInstance())
    private val ear = FakeEar { engine.speaking }
    private val brain = SessionBrain()
    private val bar = OpenBar()
    private val loop = AssistantLoop(ear, voice, brain, bar, scope)

    @Before
    fun setUp() {
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        loop.listen()
        ear.hear("call mom")
        awaitWords()
        assertTrue(engine.lastSpokenText, engine.lastSpokenText.contains("home or work"))
    }

    @After
    fun end() {
        voice.release()
        scope.cancel()
    }

    @Test
    fun `a question that ends in a choice is over before it listens`() {
        pass(6_000)
        assertTrue(engine.speaking)
        assertFalse("still saying work", ear.open)
        engine.finish()
        pass(PhoneVoice.TAIL_MS - 10)
        assertFalse("the last word is still in the room", ear.open)
        pass(20)
        assertTrue(ear.open)
        assertTrue(engine.isStopped)
    }

    @Test
    fun `over bluetooth it waits for the late sound too`() {
        shadowOf(audio).setOutputDevices(
            listOf(AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()),
        )
        engine.finish()
        pass(PhoneVoice.BLUETOOTH_TAIL_MS - 10)
        assertFalse(ear.open)
        pass(20)
        assertTrue(ear.open)
    }

    @Test
    fun `it listens each time it asks again, then leaves the buttons`() {
        listOf("banana", "maybe").forEach { unclear ->
            finish()
            assertTrue("after \"$unclear\" it asks again", ear.open)
            ear.hear(unclear)
            assertTrue(brain.reply?.question == true)
        }
        finish()
        ear.hear("purple")
        assertTrue(brain.reply?.question == false)
        finish()
        pass(60_000)
        assertFalse("it gave up", ear.open)
        assertEquals(2, brain.reply?.choices?.size)
        assertEquals("the buttons stay", 0, bar.closed)
        assertEquals(4, engine.spokenTextList.size)
    }

    @Test
    fun `the spoken choice is taken`() {
        finish()
        ear.hear("work")
        assertEquals(listOf("work"), brain.called)
        finish()
        pass(10_000)
        assertEquals(1, bar.closed)
    }

    private fun finish() {
        awaitWords()
        engine.finish()
        pass(500)
    }

    /** The voice first guesses the language on another thread, so this can't only move the clock. */
    private fun awaitWords() {
        val end = System.currentTimeMillis() + 10_000
        while (!engine.speaking) {
            check(System.currentTimeMillis() < end) { "it never spoke" }
            pass(1)
            Thread.sleep(1)
        }
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private inner class SessionBrain : AssistantLoop.Brain {
        val called = mutableListOf<String>()
        override var working = false
        override var reply: AssistantReply? = null
        private val session =
            AssistantSession(
                { error("no model needed") },
                confirmAction = { id -> success("Okay, calling Mom.").also { called += id } },
            ) { _, _ ->
                val choices = JSONArray(
                    listOf("home", "work").map {
                        JSONObject().put("id", it).put("label", it.replaceFirstChar(Char::uppercase)).put("detail", "")
                    }
                )
                success("Which number should I call for Mom, home or work?").apply {
                    getJSONObject("data").put("confirmation", true).put("choices", choices)
                }
            }

        override fun submit(text: String, alternatives: List<String>, voice: Boolean) {
            working = true
            scope.launch {
                val answer = session.respond(text, "model", "low", "now")
                working = false
                reply = answer
                loop.onReply(answer)
            }
        }

        override fun cancel() = Unit

        private fun success(message: String) = JSONObject().put("ok", true).put("data", JSONObject().put("message", message))
    }

    /** Speaks until the test says the words are over. */
    @Implements(TextToSpeech::class)
    class Engine : ShadowTextToSpeech() {
        private var id: String? = null
        val speaking get() = id != null

        fun finish() {
            val over = id
            id = null
            if (over != null) utteranceProgressListener.onDone(over)
        }

        @Implementation
        override fun speak(text: CharSequence, queueMode: Int, params: Bundle?, utteranceId: String?): Int {
            // Only for the words it keeps; its own idea of being done carries no known id.
            super.speak(text, queueMode, params, "none")
            id = utteranceId
            utteranceId?.let(utteranceProgressListener::onStart)
            return TextToSpeech.SUCCESS
        }

        @Implementation
        override fun stop(): Int {
            id = null
            return super.stop()
        }

        @Implementation
        fun isSpeaking(): Boolean = speaking
    }
}

package com.vkpdeveloper.ftw.chatgpt.voice

import android.speech.SpeechRecognizer
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.ComposerAction
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.composerAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val engine = FakeEngine()
    private val texts = mutableListOf<String>()
    private val problems = mutableListOf<String>()
    private val dictation = Dictation(scope, { engine }, { texts += it }, { problems += it }, restartDelayMs = 0)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `long dictation keeps listening after each pause and joins the pieces`() {
        dictation.start()
        engine.events.onWords("Plan a quiet week.")
        // Android ends a stretch on a pause with nothing said, as an error.
        engine.events.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        // The service can still be letting go of the last stretch.
        engine.events.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        engine.events.onWords("Mornings start without apps.")
        engine.events.onPartial("And remind me")
        assertEquals(5, engine.listens)
        assertEquals(Dictation.Phase.RECORDING, dictation.phase)

        dictation.stop()
        assertEquals(Dictation.Phase.FINISHING, dictation.phase)
        engine.events.onWords("And remind me on Sunday")

        assertEquals(listOf("Plan a quiet week. Mornings start without apps. And remind me on Sunday"), texts)
        assertEquals(Dictation.Phase.IDLE, dictation.phase)
        assertTrue(engine.destroyed)
    }

    @Test
    fun `done keeps the last partial words when the final result is empty`() {
        dictation.start()
        engine.events.onWords("First part.")
        engine.events.onPartial("second part")
        dictation.stop()
        engine.events.onWords("")
        assertEquals(listOf("First part. second part"), texts)
    }

    @Test
    fun `cancel inserts nothing, even when words arrive afterwards`() {
        dictation.start()
        val stale = engine.events
        stale.onWords("Something I said")
        val current = engine.events
        dictation.cancel()
        current.onWords("Late words")
        assertEquals(emptyList<String>(), texts)
        assertEquals(emptyList<String>(), problems)
        assertEquals(Dictation.Phase.IDLE, dictation.phase)
        assertTrue(engine.destroyed)
    }

    @Test
    fun `nothing said says so instead of inserting`() {
        dictation.start()
        dictation.stop()
        engine.events.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(emptyList<String>(), texts)
        assertEquals(listOf(Dictation.NOTHING_HEARD), problems)
    }

    @Test
    fun `a real error keeps what was heard and explains`() {
        dictation.start()
        engine.events.onWords("Keep this")
        engine.events.onError(SpeechRecognizer.ERROR_NETWORK)
        assertEquals(listOf("Keep this"), texts)
        assertEquals(1, problems.size)
        assertEquals(Dictation.Phase.IDLE, dictation.phase)
    }

    @Test
    fun `a recognizer that ends every stretch at once stops instead of spinning`() {
        dictation.start()
        repeat(Dictation.MAX_QUIET_STRETCHES + 5) {
            if (dictation.phase == Dictation.Phase.RECORDING) engine.events.onError(SpeechRecognizer.ERROR_NO_MATCH)
        }
        assertEquals(Dictation.Phase.IDLE, dictation.phase)
        assertEquals(listOf(Dictation.NOTHING_HEARD), problems)
    }

    @Test
    fun `transcript is added after existing text, never replacing it`() {
        assertEquals("Hello", VoiceText.appendTo("", "Hello"))
        assertEquals("Hello", VoiceText.appendTo("  ", "Hello"))
        assertEquals("Draft so far Hello", VoiceText.appendTo("Draft so far", "Hello"))
        assertEquals("Line one\nHello", VoiceText.appendTo("Line one\n", "Hello"))
    }

    @Test
    fun `mic until there is something to send, then send`() {
        val idle = Dictation.Phase.IDLE
        fun action(hasDraft: Boolean, blocked: Boolean = false, responding: Boolean = false, voice: Dictation.Phase? = idle, close: Boolean = false) =
            composerAction(voice, responding, hasDraft, blocked, close)

        assertEquals(ComposerAction.MIC to true, action(hasDraft = false))
        assertEquals(ComposerAction.SEND to true, action(hasDraft = true))
        // Inside search the mic wins over Close while the box is empty.
        assertEquals(ComposerAction.MIC to true, action(hasDraft = false, close = true))
        // Out of messages: the mic still fills the box, Send stays off.
        assertEquals(ComposerAction.MIC to true, action(hasDraft = false, blocked = true))
        assertEquals(ComposerAction.SEND to false, action(hasDraft = true, blocked = true))
        assertEquals(ComposerAction.STOP to true, action(hasDraft = false, responding = true))
        assertEquals(ComposerAction.DONE to true, action(hasDraft = true, voice = Dictation.Phase.RECORDING))
        assertEquals(ComposerAction.DONE to false, action(hasDraft = false, voice = Dictation.Phase.FINISHING))
        // No speech service on the phone: the old Close and Send.
        assertEquals(ComposerAction.CLOSE to true, action(hasDraft = false, voice = null, close = true))
        assertEquals(ComposerAction.SEND to false, action(hasDraft = false, voice = null))
    }

    private class FakeEngine : SpeechEngine {
        lateinit var events: SpeechEvents
        var listens = 0
        var destroyed = false

        override fun listen(events: SpeechEvents) {
            this.events = events
            listens++
        }

        override fun stop() = Unit

        override fun destroy() {
            destroyed = true
        }
    }
}

package com.vkpdeveloper.ftw.assistant

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EarTurnTest {
    private val clock = FakeClock()
    private val source = FakeSource()
    private val events = RecordedEvents()

    private fun turn(answering: Boolean = false) = EarTurn(source, clock, answering, events)

    /** A listen on the default service with the microphone open. */
    private fun hearing(answering: Boolean = false) = turn(answering).also {
        source.onDeviceReady = false
        it.start()
        source.report.onOpen()
    }

    @Test
    fun `ready is reported only once the recognizer says so`() {
        turn().start()
        assertEquals(emptyList<String>(), events.log)
        source.report.onOpen()
        assertEquals(listOf("ready"), events.log)
    }

    @Test
    fun `heard, best guess first, after one end`() {
        hearing()
        source.report.onSpeech()
        source.report.onWords("call")
        source.report.onWords("call mom")
        source.report.onSpeechEnd()
        source.report.onResults(listOf("Call Mom", " ", "Call Tom", "Call Mom"))
        assertEquals(
            listOf("ready", "partial call", "partial call mom", "end", "heard Call Mom|Call Tom"),
            events.log,
        )
        assertTrue(source.destroyed)
    }

    @Test
    fun `nobody speaking is silence without an end, mumbling is silence after one`() {
        hearing()
        source.report.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertEquals(listOf("ready", "silence"), events.log)

        events.log.clear()
        hearing()
        source.report.onSpeech()
        source.report.onSpeechEnd()
        source.report.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(listOf("ready", "end", "silence"), events.log)
    }

    @Test
    fun `a recognizer that never notices silence is stopped, sooner for an answer`() {
        hearing(answering = true)
        clock.advance(EarTurn.NO_ANSWER_MS)
        assertEquals(1, source.stops)
        clock.advance(EarTurn.NOTHING_SAID_MS)
        assertEquals(listOf("ready", "silence"), events.log)
    }

    @Test
    fun `the last partial is used when results never come`() {
        hearing()
        source.report.onWords("set a timer")
        source.report.onSpeechEnd()
        clock.advance(EarTurn.QUIET_MS + EarTurn.RESULT_MS - 1)
        assertFalse(events.over)
        clock.advance(1)
        assertEquals("heard set a timer", events.log.last())
    }

    @Test
    fun `the result is asked for once it stays quiet`() {
        hearing()
        source.report.onSpeech()
        source.report.onWords("call mom")
        source.report.onSpeechEnd()
        clock.advance(EarTurn.QUIET_MS - 1)
        assertEquals(0, source.stops)
        assertEquals("partial call mom", events.log.last())
        clock.advance(1)
        assertEquals(1, source.stops)
        assertEquals("end", events.log.last())
        source.report.onSpeechEnd()
        source.report.onResults(listOf("Call Mom", "Call Tom"))
        assertEquals("heard Call Mom|Call Tom", events.log.last())
        clock.advance(120_000)
        assertEquals(1, source.stops)
    }

    @Test
    fun `a pause in the middle of a sentence is not its end`() {
        hearing()
        source.report.onSpeech()
        source.report.onWords("okay call")
        source.report.onSpeechEnd()
        clock.advance(EarTurn.QUIET_MS - 1)
        source.report.onSpeech()
        clock.advance(EarTurn.PAUSE_MS - 1)
        assertEquals(0, source.stops)
        source.report.onWords("okay call mom")
        source.report.onSpeechEnd()
        clock.advance(EarTurn.QUIET_MS)
        source.report.onResults(emptyList())
        assertEquals(
            listOf("ready", "partial okay call", "partial okay call mom", "end", "heard okay call mom"),
            events.log,
        )
        assertEquals(1, source.stops)
    }

    @Test
    fun `words that come just after the end of speech are kept, without the long wait`() {
        hearing()
        source.report.onSpeech()
        source.report.onWords("okay call")
        source.report.onSpeechEnd()
        clock.advance(EarTurn.QUIET_MS - 1)
        source.report.onWords("okay call mom")
        clock.advance(EarTurn.QUIET_MS - 1)
        assertEquals(0, source.stops)
        clock.advance(1)
        assertEquals(1, source.stops)
        // Nothing comes back: the safety net.
        clock.advance(EarTurn.RESULT_MS)
        assertEquals("heard okay call mom", events.log.last())
    }

    @Test
    fun `the end of speech never makes a short yes take longer`() {
        hearing(answering = true)
        source.report.onSpeech()
        source.report.onWords("yes")
        clock.advance(EarTurn.SHORT_ANSWER_PAUSE_MS - 100)
        source.report.onSpeechEnd()
        clock.advance(100)
        assertEquals(1, source.stops)
    }

    @Test
    fun `a service that answers by itself is not told to stop`() {
        hearing()
        source.report.onSpeech()
        source.report.onWords("call mom")
        source.report.onSpeechEnd()
        clock.advance(EarTurn.QUIET_MS - 1)
        source.report.onResults(listOf("Call Mom"))
        clock.advance(120_000)
        assertEquals(listOf("ready", "partial call mom", "end", "heard Call Mom"), events.log)
        assertEquals(0, source.stops)
    }

    @Test
    fun `an error after it was told to stop keeps the words`() {
        hearing()
        source.report.onSpeech()
        source.report.onWords("call mom")
        source.report.onSpeechEnd()
        clock.advance(EarTurn.QUIET_MS)
        assertEquals(1, source.stops)
        source.report.onError(SpeechRecognizer.ERROR_CLIENT)
        assertEquals("heard call mom", events.log.last())
    }

    @Test
    fun `the last partial is used when the end is an error or empty`() {
        for (finish in listOf<(SpeechSource.Report) -> Unit>(
            { it.onError(SpeechRecognizer.ERROR_NO_MATCH) },
            { it.onSpeechEnd(); it.onError(SpeechRecognizer.ERROR_NETWORK_TIMEOUT) },
            { it.onResults(listOf("")) },
        )) {
            hearing()
            source.report.onWords("open maps")
            finish(source.report)
            assertEquals("heard open maps", events.log.last())
        }
    }

    @Test
    fun `a short yes is wrapped up quickly, a longer answer gets time to pause`() {
        hearing(answering = true)
        source.report.onWords("yes")
        clock.advance(EarTurn.SHORT_ANSWER_PAUSE_MS)
        assertEquals(1, source.stops)
        source.report.onResults(listOf("yes"))
        assertEquals("heard yes", events.log.last())

        source.stops = 0
        hearing(answering = true)
        source.report.onWords("tell her I will be")
        clock.advance(EarTurn.PAUSE_MS - 1)
        assertEquals(0, source.stops)
    }

    @Test
    fun `new words keep it open, repeated ones do not`() {
        hearing()
        source.report.onWords("remind me to")
        clock.advance(EarTurn.PAUSE_MS - 1)
        source.report.onWords("remind me to buy milk")
        clock.advance(EarTurn.PAUSE_MS - 1)
        assertEquals(0, source.stops)
        source.report.onWords("remind me to buy milk")
        clock.advance(1)
        assertEquals(1, source.stops)
        assertEquals(1, events.log.count { it == "partial remind me to buy milk" })
    }

    @Test
    fun `talk that never stops ends after a minute`() {
        hearing()
        var said = "news"
        repeat(80) {
            said += " more"
            source.report.onWords(said)
            clock.advance(1_000)
        }
        assertEquals(1, source.stops)
        assertTrue(events.log.last().startsWith("heard news more"))
    }

    @Test
    fun `an empty partial never clears the words`() {
        hearing()
        source.report.onWords("call mom")
        source.report.onWords("")
        assertEquals("partial call mom", events.log.last())
        assertFalse(events.log.contains("partial "))
    }

    @Test
    fun `busy is retried once by itself, then said`() {
        hearing()
        source.report.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertTrue(source.destroyed)
        assertEquals(1, source.starts.size)
        clock.advance(EarTurn.RETRY_PAUSE_MS)
        assertEquals(listOf(false, false), source.starts)
        // Until it is open again nobody is told to talk.
        assertEquals(listOf("ready", "reopening"), events.log)
        source.report.onOpen()
        assertEquals(listOf("ready", "reopening", "ready"), events.log)

        source.report.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertEquals("problem " + EarTurn.message(SpeechRecognizer.ERROR_RECOGNIZER_BUSY), events.log.last())
    }

    @Test
    fun `a connection that was gone for a moment is tried once more`() {
        for (error in listOf(SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)) {
            source.reset()
            events.log.clear()
            hearing()
            source.report.onError(error)
            clock.advance(EarTurn.RETRY_PAUSE_MS)
            source.report.onOpen()
            assertEquals(listOf("ready", "reopening", "ready"), events.log)
            source.report.onError(error)
            assertEquals("problem " + EarTurn.message(error), events.log.last())
            assertEquals(listOf(false, false), source.starts)
        }
    }

    @Test
    fun `an error before the microphone opened is not silence`() {
        turn().start()
        source.report.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(emptyList<String>(), events.log)
        clock.advance(EarTurn.RETRY_PAUSE_MS)
        source.report.onOpen()
        source.report.onResults(listOf("hello"))
        assertEquals(listOf("ready", "heard hello"), events.log)
    }

    @Test
    fun `on-device that can't do the language falls back unnoticed`() {
        source.onDeviceReady = true
        turn().start()
        source.report.onError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        assertEquals(listOf(true, false), source.starts)
        assertEquals(1, source.onDeviceFailures)
        assertEquals(true, source.lastFailureSure)
        source.report.onOpen()
        source.report.onResults(listOf("hello"))
        assertEquals(listOf("ready", "heard hello"), events.log)
    }

    @Test
    fun `on-device that keeps failing is retried once and then falls back`() {
        source.onDeviceReady = true
        turn().start()
        source.report.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        clock.advance(EarTurn.RETRY_PAUSE_MS)
        source.report.onError(SpeechRecognizer.ERROR_CLIENT)
        assertEquals(listOf(true, true, false), source.starts)
        // The default service gets its own retry, and no more than that.
        source.report.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        clock.advance(EarTurn.RETRY_PAUSE_MS)
        assertEquals(listOf(true, true, false, false), source.starts)
        assertEquals(emptyList<String>(), events.log)
        source.report.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        assertTrue(events.log.single().startsWith("problem "))
    }

    @Test
    fun `on-device that never opens falls back`() {
        source.onDeviceReady = true
        turn().start()
        clock.advance(EarTurn.ON_DEVICE_OPEN_MS)
        assertEquals(listOf(true, false), source.starts)
        assertEquals(false, source.lastFailureSure)
        clock.advance(EarTurn.OPEN_MS)
        assertTrue(events.log.single().startsWith("problem "))
    }

    @Test
    fun `on-device that opens and then breaks off shows that nobody is listening`() {
        source.onDeviceReady = true
        turn().start()
        source.report.onOpen()
        source.report.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        clock.advance(EarTurn.RETRY_PAUSE_MS + EarTurn.ON_DEVICE_OPEN_MS)
        assertEquals(listOf(true, true, false), source.starts)
        assertEquals(listOf("ready", "reopening"), events.log)
        source.report.onOpen()
        assertEquals(listOf("ready", "reopening", "ready"), events.log)
    }

    @Test
    fun `failing in the middle of a sentence asks for it again instead of guessing`() {
        source.onDeviceReady = true
        turn().start()
        source.report.onOpen()
        source.report.onWords("send a message to")
        source.report.onError(SpeechRecognizer.ERROR_SERVER)
        assertEquals("problem " + EarTurn.SAY_AGAIN, events.log.last())
        assertEquals(1, source.onDeviceFailures)
        assertEquals(1, source.starts.size)
    }

    @Test
    fun `no connection is told apart from silence`() {
        hearing()
        source.report.onSpeech()
        source.report.onSpeechEnd()
        source.report.onError(SpeechRecognizer.ERROR_NETWORK)
        assertEquals("problem " + EarTurn.message(SpeechRecognizer.ERROR_NETWORK), events.log.last())
    }

    @Test
    fun `a slow language check doesn't hold up the microphone`() {
        source.onDeviceReady = null
        turn().start()
        clock.advance(EarTurn.CHOICE_WAIT_MS)
        assertEquals(listOf(false), source.starts)
        source.answer(true)
        assertEquals(listOf(false), source.starts)
    }

    @Test
    fun `a recognizer that can't be started is a problem, not a crash`() {
        source.failStart = true
        turn().start()
        clock.advance(0)
        assertTrue(events.log.single().startsWith("problem "))
        assertTrue(source.destroyed)
    }

    @Test
    fun `finish reports the words so far`() {
        val turn = hearing()
        source.report.onWords("call mom")
        turn.finish()
        turn.finish()
        source.report.onSpeechEnd()
        assertEquals(1, source.stops)
        source.report.onResults(listOf("call mom"))
        assertEquals(listOf("ready", "partial call mom", "end", "heard call mom"), events.log)
    }

    @Test
    fun `finish before the microphone opened is silence at once`() {
        val turn = turn()
        turn.start()
        turn.finish()
        assertEquals(listOf("silence"), events.log)
    }

    @Test
    fun `nothing is reported after a cancel, wherever it was`() {
        val moments = listOf<Pair<String, (EarTurn) -> Unit>>(
            "choosing" to { source.onDeviceReady = null; it.start() },
            "opening" to { it.start() },
            "hearing" to { it.start(); source.report.onOpen() },
            "partial" to { it.start(); source.report.onWords("call") },
            "waiting for results" to { it.start(); source.report.onWords("call"); source.report.onSpeechEnd() },
            "retrying" to { it.start(); source.report.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY) },
            "fallen back" to {
                source.onDeviceReady = true
                it.start()
                source.report.onError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
            },
        )
        for ((moment, reach) in moments) {
            source.onDeviceReady = false
            source.reset()
            val turn = turn()
            reach(turn)
            events.log.clear()
            turn.cancel()
            val starts = source.starts.size
            source.last?.run {
                onOpen()
                onWords("late words")
                onSpeechEnd()
                onResults(listOf("late words"))
                onError(SpeechRecognizer.ERROR_CLIENT)
            }
            source.answer(true)
            clock.advance(120_000)
            assertEquals(moment, emptyList<String>(), events.log)
            assertEquals(moment, starts, source.starts.size)
            assertTrue(moment, source.destroyed)
        }
    }

    @Test
    fun `there is one ending, even with late callbacks`() {
        hearing()
        val report = source.report
        report.onResults(listOf("call mom"))
        report.onResults(listOf("call mom"))
        report.onError(SpeechRecognizer.ERROR_CLIENT)
        clock.advance(120_000)
        assertEquals(listOf("ready", "heard call mom"), events.log)
    }

    @Test
    fun `cancelling from inside an event stops everything after it`() {
        lateinit var turn: EarTurn
        events.onReady = { turn.cancel() }
        turn = turn()
        turn.start()
        source.report.onWords("call mom")
        clock.advance(120_000)
        assertEquals(listOf("ready"), events.log)
    }

    @Test
    fun `words said before a pause survive a recognizer that starts over`() {
        hearing()
        source.report.onSpeech()
        source.report.onWords("send a message to mom")
        source.report.onSpeech()
        source.report.onWords("saying")
        source.report.onWords("saying I am late")
        assertEquals("partial send a message to mom saying I am late", events.log.last())
        source.report.onResults(listOf("Saying I am late", "Saying I'm late"))
        assertEquals(
            "heard send a message to mom Saying I am late|send a message to mom Saying I'm late",
            events.log.last(),
        )
    }

    @Test
    fun `words are not doubled when the recognizer keeps them itself`() {
        hearing()
        source.report.onSpeech()
        source.report.onWords("cool mom")
        source.report.onSpeech()
        source.report.onWords("call mom on")
        source.report.onResults(listOf("Call mom on speaker"))
        assertEquals("heard Call mom on speaker", events.log.last())
    }

    @Test
    fun `the last update's other guesses count when the result is empty, and only then`() {
        hearing()
        source.report.onWords("call Rahul", listOf("call Raoul"))
        source.report.onWords("call Raghav Sharma", listOf("call Rahul Sharma", "", "call Raghav"))
        source.report.onResults(emptyList())
        assertEquals("heard call Raghav Sharma|call Rahul Sharma|call Raghav", events.log.last())

        hearing()
        source.report.onWords("call Raghav Sharma", listOf("call Rahul Sharma"))
        source.report.onResults(listOf("Call Raghav Sharma"))
        assertEquals("heard Call Raghav Sharma", events.log.last())
    }

    @Test
    fun `a last update that drops most of the words doesn't win`() {
        hearing()
        source.report.onWords("7 30 in the evening")
        source.report.onSpeechEnd()
        source.report.onWords("7")
        assertEquals("partial 7 30 in the evening", events.log.last())
        source.report.onResults(listOf("7", "7:30 in the evening"))
        assertEquals("heard 7 30 in the evening|7|7:30 in the evening", events.log.last())
    }

    @Test
    fun `a correction wins, also one that only takes a word back`() {
        for ((first, corrected) in listOf(
            "call mom at" to "call mom",
            "stop the" to "stop",
            "call tom on speaker" to "call mom",
            "set an alarm for 7 30" to "set a timer",
        )) {
            hearing()
            source.report.onWords(first)
            source.report.onWords(corrected)
            source.report.onResults(emptyList())
            assertEquals("heard $corrected", events.log.last())
        }
    }

    @Test
    fun `a no is never turned back into what it was taken for before`() {
        for (first in listOf("yes no", "no problem go ahead", "no yes call her")) {
            hearing(answering = true)
            source.report.onWords(first)
            source.report.onWords("no")
            source.report.onResults(emptyList())
            assertEquals("heard no", events.log.last())
        }
    }

    @Test
    fun `an earlier part that comes back in the final words is not doubled`() {
        hearing()
        source.report.onWords("call mom")
        source.report.onSpeech()
        source.report.onWords("on speaker")
        source.report.onResults(listOf("Call mom on speaker"))
        assertEquals("heard Call mom on speaker", events.log.last())
    }

    @Test
    fun `unsure words are shown once`() {
        assertEquals("call mom", SpokenWords.withUnsure("call", "mom"))
        assertEquals("call mom", SpokenWords.withUnsure("call mom", "mom"))
        assertEquals("call mom", SpokenWords.withUnsure("call", "call mom"))
        assertEquals("call", SpokenWords.withUnsure("", "call"))
        assertEquals("call", SpokenWords.withUnsure(" call ", ""))
    }

    private class FakeClock : EarClock {
        private var time = 0L
        private var due: Pair<Long, () -> Unit>? = null

        override fun now() = time

        override fun wake(ms: Long, then: () -> Unit) {
            due = time + ms to then
        }

        override fun sleep() {
            due = null
        }

        fun advance(ms: Long) {
            val until = time + ms
            while (true) {
                val (at, then) = due ?: break
                if (at > until) break
                due = null
                time = at
                then()
            }
            time = until
        }
    }

    private class FakeSource : SpeechSource {
        /** Null leaves the language check unanswered. */
        var onDeviceReady: Boolean? = false
        var failStart = false
        val starts = mutableListOf<Boolean>()
        var stops = 0
        var destroyed = false
        var onDeviceFailures = 0
        var lastFailureSure: Boolean? = null
        var last: SpeechSource.Report? = null
        val report get() = checkNotNull(last)
        private var asked: ((Boolean) -> Unit)? = null

        override fun chooseOnDevice(answer: (Boolean) -> Unit) {
            asked = answer
            onDeviceReady?.let(answer)
        }

        fun answer(ready: Boolean) {
            asked?.invoke(ready)
        }

        fun reset() {
            starts.clear()
            last = null
            asked = null
            destroyed = false
        }

        override fun start(onDevice: Boolean, report: SpeechSource.Report) {
            starts += onDevice
            last = report
            destroyed = false
            if (failStart) throw SecurityException("no")
        }

        override fun stop() {
            stops++
        }

        override fun destroy() {
            destroyed = true
        }

        override fun onDeviceFailed(sure: Boolean) {
            onDeviceFailures++
            lastFailureSure = sure
        }
    }
}

/** What an [AssistantEar] reported, in order. */
internal class RecordedEvents : AssistantEar.Events {
    val log = mutableListOf<String>()
    var onReady: () -> Unit = {}
    val over get() = log.any { it.startsWith("heard") || it == "silence" || it.startsWith("problem") }

    override fun onReady() {
        log += "ready"
        onReady.invoke()
    }

    override fun onReopening() {
        log += "reopening"
    }

    override fun onLevel(level: Float) = Unit

    override fun onPartial(text: String) {
        log += "partial $text"
    }

    override fun onEnd() {
        log += "end"
    }

    override fun onHeard(alternatives: List<String>) {
        log += "heard " + alternatives.joinToString("|")
    }

    override fun onSilence() {
        log += "silence"
    }

    override fun onProblem(message: String) {
        log += "problem $message"
    }
}

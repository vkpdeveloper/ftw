package com.vkpdeveloper.ftw.assistant

import android.app.Application
import android.os.Looper
import com.vkpdeveloper.ftw.assistant.AssistantLoop.Phase
import com.vkpdeveloper.ftw.assistant.AssistantLoop.PhoneCall
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Whole talks with a pretend microphone and voice. Robolectric only gives the clock. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AssistantLoopTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Main.immediate)
    private val voice = FakeVoice()
    private val ear = FakeEar { voice.saying != null }
    private val brain = FakeBrain()
    private val bar = OpenBar()
    private val loop = AssistantLoop(ear, voice, brain, bar, scope)

    private val askCall =
        AssistantReply("Do you want me to call Mom?", choices = listOf(AssistantChoice("mom", "Call", "")), question = true)
    private val answer = AssistantReply("Pune is lovely in winter.")
    private val timerSet = AssistantReply("Timer set.", completedAction = true, closes = true)

    @After
    fun end() = scope.cancel()

    @Test
    fun `call mom, hands free`() {
        loop.listen()
        assertEquals("not listening before the microphone is open", Phase.OPENING, loop.phase)
        ear.events().onReady()
        assertEquals(Phase.LISTENING, loop.phase)
        ear.hear("okay call mom", "ok call mum")
        assertEquals(listOf("okay call mom"), brain.asked)

        brain.answer(askCall)
        assertEquals("Do you want me to call Mom?", voice.saying)
        assertEquals(Phase.SPEAKING, loop.phase)
        assertFalse("the microphone waits for the last word", ear.open)

        voice.finish()
        assertTrue(ear.open)
        assertTrue("it knows a short yes is coming", ear.shortAnswer)
        ear.hear("yes")
        assertEquals("yes", brain.asked.last())

        var called = false
        val request = scope.launch {
            loop.announce("Okay, calling Mom.")
            called = true
        }
        assertEquals("Okay, calling Mom.", voice.saying)
        assertTrue(loop.announcing)
        assertFalse("the call waits for the words", called)
        voice.finish()
        assertTrue(called)
        assertTrue(request.isCompleted)

        brain.answer(AssistantReply("Okay, calling Mom.", completedAction = true, closes = true))
        assertNull("said once, not twice", voice.saying)
        assertEquals(listOf("Do you want me to call Mom?", "Okay, calling Mom."), voice.said)
        pass(5_000)
        assertEquals(1, bar.closed)
        assertFalse(ear.open)
    }

    @Test
    fun `other sound stays paused from the first word to the last`() {
        speak("call mom")
        brain.answer(askCall)
        voice.finish()
        ear.hear("yes")
        assertEquals("no gap for music to come back in", listOf(true), bar.sound)
        brain.answer(answer)
        voice.finish()
        assertEquals(listOf(true, false), bar.sound)
    }

    @Test
    fun `however a talk ends, other sound comes back`() {
        val ask = { brain.answer(askCall) }
        val ends = listOf<Pair<String, () -> Unit>>(
            "heard nothing" to { loop.listen(); ear.silence() },
            "no microphone" to { loop.listen(); ear.events().onProblem("No microphone.") },
            "closed while listening" to { loop.listen(); loop.quiet() },
            "covered while listening" to { loop.listen(); loop.away() },
            "covered while thinking" to { loop.away() },
            "typing while listening" to { loop.listen(); loop.type() },
            "closed while thinking" to { loop.quiet(); brain.cancel() },
            "typing while thinking" to { loop.type() },
            "tap while thinking" to { loop.tap { brain.cancel() } },
            "typed request while thinking" to { loop.send("time") },
            "failed" to { brain.answer(AssistantReply("No connection.", failed = true)); voice.finish() },
            "answer with speaking off" to { bar.speakAnswers = false; brain.answer(answer) },
            "answer after the screen is gone" to { bar.visible = false; brain.answer(answer) },
            "answer read out" to { brain.answer(answer); voice.finish() },
            "touched while speaking" to { brain.answer(answer); loop.touched(); loop.lifted() },
            "closed while speaking" to { brain.answer(answer); loop.quiet() },
            "done" to { brain.answer(timerSet); voice.finish() },
            "question left in silence" to { ask(); voice.finish(); ear.silence() },
            "question tapped" to { ask(); voice.finish(); loop.tap { brain.confirm("mom") }; brain.answer(timerSet) },
            "phone rings during the question" to { ask(); bar.call = PhoneCall.RINGING; voice.finish() },
            "cancelled while announcing" to { brain.job = announce(); loop.tap {} },
            "phone rings before the announcement" to { bar.call = PhoneCall.RINGING; brain.job = announce() },
            "announced, but nothing came of it" to {
                announce()
                voice.finish()
                bar.visible = false
                loop.away()
                brain.answer(AssistantReply("I couldn't call.", failed = true))
            },
        )
        ends.forEach { (end, act) ->
            bar.visible = true
            bar.call = PhoneCall.NONE
            bar.speakAnswers = true
            speak("call mom")
            assertEquals("$end: paused while thinking", true, bar.sound.last())
            act()
            assertEquals(end, false, bar.sound.last())
            loop.quiet()
        }
    }

    @Test
    fun `an answer that comes at once keeps other sound paused while it is spoken`() {
        brain.atOnce = askCall
        speak("call mom")
        assertEquals("Do you want me to call Mom?", voice.saying)
        assertEquals(listOf(true), bar.sound)
    }

    @Test
    fun `a tap on Call stops the microphone and acts without a word`() {
        speak("call mom")
        brain.answer(askCall)
        voice.finish()
        assertTrue(ear.open)

        loop.tap { brain.confirm("mom") }
        assertFalse(ear.open)
        assertEquals(listOf("mom"), brain.confirmed)
        var called = false
        scope.launch {
            loop.announce("Okay, calling Mom.")
            called = true
        }
        assertTrue("a tapped call goes out at once", called)
        assertNull(voice.saying)
    }

    @Test
    fun `a tap on Call cuts the question short`() {
        speak("call mom")
        brain.answer(askCall)
        loop.touched()
        loop.tap { brain.confirm("mom") }
        assertNull(voice.saying)
        pass(10_000)
        assertFalse("the question it cut short doesn't open the microphone later", ear.open)
        assertEquals(listOf("mom"), brain.confirmed)
    }

    @Test
    fun `touching the bar stops the words and keeps the answer`() {
        speak("tell me about pune")
        brain.answer(answer)
        assertEquals(answer.text, voice.saying)
        loop.touched()
        assertNull(voice.saying)
        assertEquals(Phase.IDLE, loop.phase)
        assertEquals(false, bar.sound.last())
        pass(30_000)
        assertFalse(ear.open)
        assertEquals(0, bar.closed)
    }

    @Test
    fun `touching the bar while it listens doesn't close the microphone`() {
        speak("call mom")
        brain.answer(askCall)
        voice.finish()
        loop.touched()
        assertTrue(ear.open)
    }

    @Test
    fun `the microphone button cuts in on the words and listens`() {
        speak("tell me about pune")
        brain.answer(answer)
        loop.listen()
        assertNull(voice.saying)
        assertTrue(ear.open)
        ear.events().onReady()
        loop.finish()
        assertEquals("a second tap is done talking", Phase.FINISHING, loop.phase)
        assertTrue(ear.finished)
    }

    @Test
    fun `typing cuts in and keeps the words heard so far`() {
        loop.listen()
        ear.events().onReady()
        ear.events().onPartial("call mo")
        assertEquals("call mo", loop.type())
        assertFalse(ear.open)
        assertEquals(Phase.TYPING, loop.phase)
    }

    @Test
    fun `a typed request gets no voice and no microphone`() {
        speak("tell me about pune")
        brain.answer(answer)
        loop.type()
        loop.send("call mom")
        brain.answer(askCall)
        pass(30_000)
        assertEquals("only the first answer was spoken", listOf(answer.text), voice.said)
        assertFalse(ear.open)
        assertEquals(0, bar.closed)
    }

    @Test
    fun `a typed action still lets the bar go once it can be read`() {
        loop.type()
        loop.send("timer for five minutes")
        brain.answer(timerSet)
        pass(1_000)
        assertEquals(0, bar.closed)
        pass(3_000)
        assertEquals(1, bar.closed)
    }

    @Test
    fun `an answer that comes while typing is only shown`() {
        speak("tell me about pune")
        loop.type()
        brain.answer(timerSet)
        pass(30_000)
        assertTrue(voice.said.isEmpty())
        assertEquals(Phase.TYPING, loop.phase)
        assertEquals("nothing closes under the keyboard", 0, bar.closed)
    }

    @Test
    fun `silence after a question ends it quietly`() {
        speak("call mom")
        brain.answer(askCall)
        voice.finish()
        ear.nobodySpeaks()
        assertEquals("", loop.notice)
        assertEquals(Phase.IDLE, loop.phase)
        pass(60_000)
        assertFalse("nobody nags", ear.open)
        assertEquals(1, voice.said.size)
        assertEquals("the buttons stay", 0, bar.closed)
        assertEquals(false, bar.sound.last())
    }

    @Test
    fun `an answer that couldn't be made out says so, and the question stays`() {
        speak("call mom")
        brain.answer(askCall)
        voice.finish()
        ear.silence()
        assertEquals("Didn't catch that.", loop.notice)
        pass(60_000)
        assertFalse("nobody nags", ear.open)
        assertEquals("only shown, not spoken", 1, voice.said.size)
        assertEquals("the buttons stay", 0, bar.closed)
    }

    @Test
    fun `silence when nothing was asked says so, and speaking again works`() {
        loop.listen()
        ear.events().onSilence()
        assertEquals("Didn't hear anything.", loop.notice)
        loop.listen()
        assertEquals("", loop.notice)
        ear.silence()
        assertEquals("there were words, but no telling which", "Didn't catch that.", loop.notice)
        loop.listen()
        assertEquals("", loop.notice)
        assertTrue(ear.open)
    }

    @Test
    fun `cutting in on a request drops it, and its late answer changes nothing`() {
        speak("tell me about pune")
        assertTrue(brain.working)
        loop.listen()
        assertEquals(1, brain.cancelled)
        assertTrue(ear.open)
        ear.events().onReady()
        loop.onReply(askCall)
        pass(30_000)
        assertNull(voice.saying)
        assertEquals(Phase.LISTENING, loop.phase)
        assertEquals(2, ear.listens)
    }

    @Test
    fun `words from a listen that was dropped are ignored`() {
        loop.listen()
        val old = ear.events()
        loop.quiet()
        old.onReady()
        old.onPartial("call")
        old.onHeard(listOf("call mom"))
        assertEquals(Phase.IDLE, loop.phase)
        assertEquals("", loop.partial)
        assertTrue(brain.asked.isEmpty())
    }

    @Test
    fun `an answer that comes after the screen is gone stays silent`() {
        speak("call mom")
        bar.visible = false
        loop.away()
        brain.answer(askCall)
        pass(30_000)
        assertTrue(voice.said.isEmpty())
        assertFalse(ear.open)
        assertEquals("the question waits for the user to come back", 0, bar.closed)
    }

    @Test
    fun `the bar goes even when the app it opened only covers it`() {
        speak("call mom")
        brain.answer(timerSet)
        bar.visible = false
        loop.away()
        assertNull(voice.saying)
        pass(2_500)
        assertEquals(1, bar.closed)
    }

    @Test
    fun `the bar goes when the answer comes after the other app did`() {
        speak("turn off my alarm")
        bar.visible = false
        loop.away()
        brain.answer(timerSet)
        pass(2_500)
        assertTrue(voice.said.isEmpty())
        assertEquals(1, bar.closed)
    }

    @Test
    fun `an answer kept by a touch stays when something covers the bar`() {
        speak("timer for five minutes")
        brain.answer(timerSet)
        loop.touched()
        bar.visible = false
        loop.away()
        pass(30_000)
        assertEquals(0, bar.closed)
    }

    @Test
    fun `a phone call during the question keeps the microphone shut`() {
        speak("call mom")
        brain.answer(askCall)
        bar.call = PhoneCall.RINGING
        voice.finish()
        assertFalse(ear.open)
    }

    @Test
    fun `a failure and a missing access stay on screen`() {
        speak("timer for five minutes")
        brain.answer(timerSet.copy(failed = true))
        voice.finish()
        pass(60_000)
        assertEquals(0, bar.closed)
        assertFalse(ear.open)
    }

    @Test
    fun `with speak answers off it still listens for the answer`() {
        bar.speakAnswers = false
        speak("call mom")
        brain.answer(askCall)
        assertTrue(voice.said.isEmpty())
        assertTrue(ear.open)
    }

    @Test
    fun `an announcement returns at once when nothing is to be said`() {
        bar.speakAnswers = false
        speak("call mom")
        assertTrue(announce().isCompleted)
        bar.speakAnswers = true
        loop.send("call mom")
        assertTrue(announce().isCompleted)
        assertTrue(voice.said.isEmpty())
    }

    @Test
    fun `an announcement ends even when the voice never does`() {
        speak("call mom")
        val request = announce()
        pass(5_000)
        assertFalse(request.isCompleted)
        pass(2_000)
        assertTrue(request.isCompleted)
        assertFalse(request.isCancelled)
        assertFalse(loop.announcing)
        assertNull("the stuck voice is shut up", voice.saying)
    }

    @Test
    fun `a failed call says so even though it was announced`() {
        speak("call mom")
        announce()
        voice.finish()
        brain.answer(AssistantReply("Couldn't start the call.", failed = true))
        assertEquals("Couldn't start the call.", voice.saying)
    }

    @Test
    fun `cutting in on an announcement drops what it was about`() {
        val ways = listOf<Pair<String, () -> Unit>>(
            "cancel" to { loop.callOff {} },
            "microphone" to { loop.listen() },
            "typing" to { loop.type() },
            "screen off" to { loop.quiet() },
        )
        ways.forEach { (way, cutIn) ->
            loop.quiet()
            speak("call mom")
            val before = brain.cancelled
            var called = false
            brain.job = scope.launch {
                loop.announce("Okay, calling Mom.")
                called = true
            }
            cutIn()
            pass(30_000)
            assertFalse(way, called)
            assertTrue(way, brain.cancelled > before)
            assertNull(way, voice.saying)
            assertFalse(way, loop.announcing)
        }
    }

    @Test
    fun `nothing starts over a ringing phone, however it was asked`() {
        val asks = listOf<Pair<String, () -> Unit>>(
            "spoken" to { speak("yes") },
            "spoken, answers off" to { bar.speakAnswers = false; speak("yes") },
            "tapped" to { loop.tap { brain.confirm("mom") } },
            "typed" to { loop.send("yes") },
        )
        asks.forEach { (how, ask) ->
            bar.call = PhoneCall.NONE
            bar.speakAnswers = true
            ask()
            bar.call = PhoneCall.RINGING
            assertDropped(how, "phone call")
        }
        assertTrue(voice.said.isEmpty())
    }

    @Test
    fun `during a call only a typed or tapped request goes on, without a word`() {
        speak("yes")
        bar.call = PhoneCall.TALKING
        assertDropped("a yes said to someone on the phone", "phone call")

        loop.send("call mom")
        val request = announce()
        assertTrue(request.isCompleted)
        assertFalse(request.isCancelled)
        assertTrue(voice.said.isEmpty())
    }

    @Test
    fun `a phone that rings during the words stops them and what they were about`() {
        speak("yes")
        brain.job = announce()
        bar.call = PhoneCall.RINGING
        loop.away()
        assertTrue(requireNotNull(brain.job).isCancelled)
        assertNull(voice.saying)
        assertTrue(loop.notice, "phone call" in loop.notice)

        // On silent, nothing says that it rings.
        bar.call = PhoneCall.NONE
        speak("yes")
        val request = announce()
        bar.call = PhoneCall.RINGING
        voice.finish()
        assertTrue(request.isCancelled)
        assertTrue(loop.notice, "phone call" in loop.notice)
    }

    @Test
    fun `a finger that is down when the words end can still stop the call`() {
        speak("yes")
        brain.job = announce()
        loop.touched()
        voice.finish()
        val request = requireNotNull(brain.job)
        assertFalse("it may be on Cancel", request.isCompleted)
        assertTrue("so Cancel stays", loop.announcing)
        loop.callOff { brain.cancel() }
        loop.lifted()
        assertTrue(request.isCancelled)
        assertFalse(loop.announcing)
    }

    @Test
    fun `a finger that lifts without Cancel lets the call go out`() {
        speak("yes")
        val request = announce()
        loop.touched()
        loop.lifted()
        assertFalse("the words come first", request.isCompleted)
        loop.touched()
        voice.finish()
        assertFalse(request.isCompleted)
        loop.lifted()
        assertTrue(request.isCompleted)
        assertFalse(request.isCancelled)
    }

    @Test
    fun `a finger that never lifts means no call, and doesn't hold things up for good`() {
        speak("yes")
        loop.touched()
        val request = announce()
        voice.finish()
        pass(4_000)
        assertTrue(request.isCancelled)
        assertTrue(brain.cancelled > 0)
        assertTrue(loop.notice.isNotBlank())
    }

    @Test
    fun `Cancel after the call went out claims nothing`() {
        speak("yes")
        announce()
        voice.finish()
        loop.callOff { throw AssertionError("too late to say it was cancelled") }
        assertEquals(0, brain.cancelled)
    }

    @Test
    fun `music stays away between the words and the call`() {
        speak("yes")
        announce()
        voice.finish()
        // The phone app covers the bar at once, mostly before the answer is back.
        bar.visible = false
        loop.away()
        brain.answer(timerSet)
        assertEquals("not let go before the call has the sound", listOf(true), bar.sound)
        pass(3_000)
        assertEquals(1, bar.closed)
        loop.quiet()
        assertEquals(listOf(true, false), bar.sound)
    }

    @Test
    fun `a question that comes at once keeps other sound paused, with speak answers off too`() {
        bar.speakAnswers = false
        brain.atOnce = askCall
        speak("call mom")
        assertTrue(ear.open)
        assertEquals(listOf(true), bar.sound)
    }

    @Test
    fun `an open question gets time to think, but silence still ends it quietly`() {
        speak("set an alarm")
        brain.answer(AssistantReply("What time?", question = true))
        voice.finish()
        assertTrue(ear.open)
        assertFalse("a short pause isn't the end of the answer", ear.shortAnswer)
        ear.nobodySpeaks()
        assertEquals("", loop.notice)
    }

    @Test
    fun `it knows whether the answer was really read out`() {
        speak("tell me about pune")
        brain.answer(answer)
        assertTrue("one voice at a time", loop.readOut)
        voice.finish()
        assertTrue(loop.readOut)

        speak("tell me about pune")
        brain.answer(answer)
        voice.finish(spoken = false)
        assertFalse("nobody heard it", loop.readOut)

        speak("tell me about pune")
        brain.answer(answer)
        loop.touched()
        assertTrue("whoever stopped it doesn't want it again", loop.readOut)

        bar.speakAnswers = false
        speak("tell me about pune")
        brain.answer(answer)
        assertFalse(loop.readOut)
    }

    @Test
    fun `a screen reader gets to finish before the microphone opens or the bar goes`() {
        bar.screenReader = true
        speak("call mom")
        brain.answer(askCall)
        voice.finish(spoken = false)
        pass(3_000)
        assertFalse("it would hear the screen reader", ear.open)
        pass(3_000)
        assertTrue(ear.open)

        val long = timerSet.copy(text = List(20) { "word" }.joinToString(" "))
        ear.hear("timer for five minutes")
        brain.answer(long)
        voice.finish(spoken = false)
        pass(10_000)
        assertEquals(0, bar.closed)
        pass(5_000)
        assertEquals(1, bar.closed)
    }

    @Test
    fun `someone who needs longer to read gets longer`() {
        bar.patience = 10
        speak("timer for five minutes")
        brain.answer(timerSet)
        voice.finish()
        pass(15_000)
        assertEquals(0, bar.closed)
        pass(5_000)
        assertEquals(1, bar.closed)
    }

    @Test
    fun `an announcement that was dropped doesn't silence the next answer`() {
        speak("call mom")
        brain.job = announce()
        loop.listen()
        ear.hear("tell me about pune")
        brain.answer(answer)
        assertEquals(answer.text, voice.saying)
    }

    private fun speak(words: String) {
        loop.listen()
        ear.events().onReady()
        ear.hear(words)
    }

    /** Announcing it stops the request, and the bar says why instead of thinking on. */
    private fun assertDropped(how: String, why: String) {
        val before = brain.cancelled
        val request = announce()
        assertTrue(how, request.isCancelled)
        assertTrue(how, brain.cancelled > before)
        assertFalse(how, loop.announcing)
        assertTrue("$how: ${loop.notice}", why in loop.notice)
    }

    private fun announce() = scope.launch { loop.announce("Okay, calling Mom.") }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private inner class FakeBrain : AssistantLoop.Brain {
        override var working = false
        override var reply: AssistantReply? = null
        val asked = mutableListOf<String>()
        val confirmed = mutableListOf<String>()
        var cancelled = 0
        var job: Job? = null
        var atOnce: AssistantReply? = null

        override fun submit(text: String, alternatives: List<String>, voice: Boolean) {
            asked += text
            working = true
            reply = null
            atOnce?.let(::answer)
        }

        fun confirm(id: String) {
            confirmed += id
            working = true
            reply = null
        }

        override fun cancel() {
            cancelled++
            job?.cancel()
            working = false
        }

        fun answer(answer: AssistantReply) {
            working = false
            reply = answer
            loop.onReply(answer)
        }
    }
}

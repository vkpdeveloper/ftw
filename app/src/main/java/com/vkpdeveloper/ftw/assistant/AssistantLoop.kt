package com.vkpdeveloper.ftw.assistant

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The conversation: the one place that opens the microphone, talks, keeps
 * quiet and lets the bar go. [AssistantActivity] passes it taps and draws its
 * [phase]; [AssistantViewModel] works out the replies. It knows no Android, so
 * a whole talk can be tested. Main thread only.
 *
 * Everything it does by itself after a reply is the one job [turn]. Whatever
 * the user does cancels that job, so nothing speaks or opens the microphone
 * after they have cut in.
 */
internal class AssistantLoop(
    private val ear: AssistantEar,
    private val voice: AssistantVoice,
    private val brain: Brain,
    private val bar: Bar,
    private val scope: CoroutineScope,
) {
    /** Works out what to answer. [AssistantViewModel]. */
    interface Brain {
        val working: Boolean

        /** The reply on screen, if any. */
        val reply: AssistantReply?

        /** A new request; one still being worked on is dropped. */
        fun submit(text: String, alternatives: List<String> = emptyList(), voice: Boolean = false)

        fun confirm(id: String)

        /** Drops the request being worked on: its reply never comes. */
        fun cancel()
    }

    /** The bar on the screen. [AssistantActivity]. */
    interface Bar {
        /** In front of the user, with no phone call ringing or going on. */
        val present: Boolean
        val speakAnswers: Boolean
        val hints: AssistantTools.SpeechHints

        /** The user stopped talking. */
        fun onSpeechEnd()

        /** An answer is on screen. */
        fun onAnswer()

        /** The conversation is over: go away. */
        fun close()

        /**
         * Keeps other apps' sound paused through a whole exchange. The ear and
         * the voice each ask for that too, but only for their own part: music
         * would come back for the second of thinking between them.
         */
        fun holdSound(on: Boolean)
    }

    enum class Phase {
        IDLE,

        /** The microphone was asked for and isn't open yet; words would be lost. */
        OPENING,
        LISTENING,

        /** Talking has ended and the last words are being worked out. */
        FINISHING,
        SPEAKING,
        TYPING,
    }

    var phase by mutableStateOf(Phase.IDLE)
        private set

    /** The words heard so far. */
    var partial by mutableStateOf("")
        private set

    /** The voice's loudness, 0 to 1. */
    var level by mutableFloatStateOf(0f)
        private set

    /** Why the microphone gave nothing, in place of an answer. */
    var notice by mutableStateOf("")
        private set

    /** Saying what is about to happen, like a call. It can still be stopped. */
    var announcing by mutableStateOf(false)
        private set

    /** The last request was spoken, so the answer is too. */
    var aloud by mutableStateOf(false)
        private set

    private var turn: Job? = null
    /** The stretch of listening whose events still count. */
    private var hearing: AssistantEar.Events? = null
    /** The answer was already said before it was done, so it isn't said again. */
    private var announced = false
    /** The talk is done, and [turn] is only waiting to let the bar go. */
    private var ending = false

    /** Opens the microphone because the user asked for it. Cuts in on whatever is going on. */
    fun listen() {
        stop()
        if (brain.working) brain.cancel()
        announced = false
        openEar()
    }

    /** The microphone button: talk, or done talking. */
    fun mic() {
        when (phase) {
            Phase.LISTENING -> {
                phase = Phase.FINISHING
                ear.finish()
            }
            Phase.OPENING, Phase.FINISHING -> Unit
            else -> listen()
        }
    }

    /**
     * The user wants to type. Returns the words heard so far, to edit. A
     * request being worked on goes on, and its answer shows without a sound.
     */
    fun type(): String {
        val words = partial
        quiet()
        announced = false
        notice = ""
        phase = Phase.TYPING
        return words
    }

    /** Sends typed words. The answer stays silent and the microphone closed. */
    fun send(text: String) {
        quiet()
        announced = false
        notice = ""
        aloud = false
        phase = Phase.IDLE
        brain.submit(text)
    }

    /** A tap on a button in the answer: stop talking and listening, and do it without a word. */
    fun tap(act: () -> Unit) {
        quiet()
        announced = false
        notice = ""
        aloud = false
        act()
    }

    /**
     * A finger landed on the bar. It stops the talking and keeps the answer up.
     * Not while [announcing]: stopping the words there would let the call go out
     * under a finger that was reaching for Cancel.
     */
    fun touched() {
        if (announcing || turn?.isActive != true) return
        quiet()
        announced = false
    }

    /** Microphone and voice off at once. An action still being announced is dropped with it. */
    fun quiet() {
        stop()
        bar.holdSound(false)
    }

    /**
     * Another app or a phone call came in front: [quiet], but a talk that was
     * done still lets the bar go. Often that app is the one it just opened, and
     * the bar would sit under it, or show again behind a small window.
     */
    fun away() {
        val done = ending
        quiet()
        if (done) closeSoon()
    }

    /** An app that covers the whole screen closes the bar itself, before this does. */
    private fun closeSoon() {
        ending = true
        turn = scope.launch {
            delay(COVERED_MS)
            bar.close()
        }
    }

    private fun stop() {
        if (announcing) brain.cancel()
        turn?.cancel()
        turn = null
        ending = false
        if (hearing != null) {
            hearing = null
            ear.cancel()
        }
        level = 0f
        partial = ""
        if (phase != Phase.TYPING) phase = Phase.IDLE
    }

    /** Shows [text] in place of an answer. */
    fun notify(text: String) {
        notice = text
    }

    /** A reply just came. Never called for a request the user dropped. */
    fun onReply(reply: AssistantReply) {
        bar.onAnswer()
        val said = announced && !reply.failed
        announced = false
        val next = TurnPolicy.next(reply, aloud)
        turn?.cancel()
        ending = false
        // Typing already, or covered: the answer shows without a sound.
        if (phase != Phase.IDLE || !bar.present) {
            bar.holdSound(false)
            if (phase == Phase.IDLE && next == NextTurn.CLOSE) closeSoon()
            return
        }
        ending = next == NextTurn.CLOSE
        turn = scope.launch {
            val reading = launch { delay(TurnPolicy.readMs(reply.text)) }
            if (aloud && !said) speak(reply.spoken)
            if (next == NextTurn.LISTEN && bar.present) {
                reading.cancel()
                openEar()
                return@launch
            }
            bar.holdSound(false)
            when (next) {
                NextTurn.CLOSE -> {
                    delay(TurnPolicy.AFTER_WORDS_MS)
                    reading.join()
                    bar.close()
                }
                else -> reading.cancel()
            }
        }
    }

    /**
     * Says [text] before the thing it is about happens, and returns once it has
     * been heard, or at once when nothing is to be said. Cancelled with the
     * request, so what it announced then never happens.
     */
    suspend fun announce(text: String) {
        if (!aloud || phase != Phase.IDLE || !bar.present) return
        announcing = true
        try {
            // The request it belongs to has its own time limit; a stuck voice must not eat it.
            announced = withTimeoutOrNull(ANNOUNCE_MS) { speak(text) } ?: true
        } finally {
            announcing = false
        }
    }

    /** False when nothing was to be said. */
    private suspend fun speak(words: String): Boolean {
        if (!bar.speakAnswers || words.isBlank()) return false
        bar.holdSound(true)
        phase = Phase.SPEAKING
        try {
            suspendCancellableCoroutine { over ->
                over.invokeOnCancellation { voice.stop() }
                voice.speak(words) { if (over.isActive) over.resume(Unit) }
            }
        } finally {
            if (phase == Phase.SPEAKING) phase = Phase.IDLE
        }
        return true
    }

    private fun openEar() {
        notice = ""
        partial = ""
        phase = Phase.OPENING
        // Before the ear takes the sound for itself, or this would take it back from it.
        bar.holdSound(true)
        val answering = brain.reply?.asks == true
        val events = Hearing(answering)
        hearing = events
        ear.listen(bar.hints, answering, events)
    }

    private inner class Hearing(private val answering: Boolean) : AssistantEar.Events {
        private var spoke = false

        override fun onReady() = live { phase = Phase.LISTENING }

        override fun onReopening() = live {
            phase = Phase.OPENING
            level = 0f
        }

        override fun onLevel(level: Float) = live { this@AssistantLoop.level = level }

        override fun onPartial(text: String) = live { partial = text }

        override fun onEnd() = live {
            spoke = true
            phase = Phase.FINISHING
            level = 0f
            bar.onSpeechEnd()
        }

        override fun onHeard(alternatives: List<String>) = over {
            aloud = true
            announced = false
            brain.submit(alternatives.first(), alternatives.drop(1), voice = true)
        }

        // After a question, silence is an answer too: the buttons stay and nobody nags.
        override fun onSilence() = over {
            if (!answering) notice = if (spoke) "Didn't catch that." else "Didn't hear anything."
        }

        override fun onProblem(message: String) = over { notice = message }

        private inline fun live(act: () -> Unit) {
            if (hearing === this) act()
        }

        private inline fun over(act: () -> Unit) = live {
            hearing = null
            level = 0f
            partial = ""
            phase = Phase.IDLE
            act()
            // An answer that came at once is already being spoken, and lets go itself.
            if (!brain.working && turn?.isActive != true) bar.holdSound(false)
        }
    }

    private companion object {
        const val ANNOUNCE_MS = 6_000L
        /** Also enough to read "Timer set." when the user is on a phone call. */
        const val COVERED_MS = 2_000L
    }
}

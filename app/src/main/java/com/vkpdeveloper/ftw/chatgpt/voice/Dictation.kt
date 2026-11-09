package com.vkpdeveloper.ftw.chatgpt.voice

import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a recognizer reports while it listens to one stretch of speech. */
internal interface SpeechEvents {
    fun onLevel(rmsdB: Float)
    fun onPartial(text: String)
    /** The stretch is over; [text] is what was said, empty when nothing was. */
    fun onWords(text: String)
    fun onError(error: Int)
}

/** Something that turns speech into text, one stretch at a time. */
internal interface SpeechEngine {
    fun listen(events: SpeechEvents)
    /** Ends the current stretch now; its words still arrive through [SpeechEvents.onWords]. */
    fun stop()
    fun destroy()
}

/**
 * Talking into the message box. Android's recognizer ends a stretch by itself
 * after a pause, so while recording each stretch's words are kept and it
 * listens again at once: the user talks as long as they like and only their
 * tap on Done ends it. Done waits briefly for the last words, then hands the
 * joined text to [onText]. Cancel drops everything.
 */
internal class Dictation(
    private val scope: CoroutineScope,
    private val newEngine: () -> SpeechEngine,
    private val onText: (String) -> Unit,
    private val onProblem: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    // A beat between stretches lets the speech service let go of the last one.
    private val restartDelayMs: Long = RESTART_DELAY_MS,
) {
    enum class Phase { IDLE, RECORDING, FINISHING }

    var phase by mutableStateOf(Phase.IDLE)
        private set
    var startedAt by mutableLongStateOf(0L)
        private set

    /**
     * Latest loudness, 0 to 1. Plain field, not state: the visualizer reads it
     * every frame while recording, and nothing should recompose per level.
     */
    var level = 0f
        private set

    private val pieces = mutableListOf<String>()
    private var partial = ""
    private var engine: SpeechEngine? = null
    private var stretch = 0
    private var finishing: Job? = null
    private var quietStretches = 0

    fun start() {
        if (phase != Phase.IDLE) return
        pieces.clear()
        partial = ""
        quietStretches = 0
        startedAt = now()
        phase = Phase.RECORDING
        engine = newEngine()
        listen()
    }

    /** Done: keep what was said. */
    fun stop() {
        if (phase != Phase.RECORDING) return
        phase = Phase.FINISHING
        level = 0f
        engine?.stop()
        finishing = scope.launch {
            delay(FINISH_WAIT_MS)
            complete()
        }
    }

    /** Throws the recording away; the message box stays as it was. */
    fun cancel() {
        if (phase == Phase.IDLE) return
        release()
    }

    private fun listen() {
        val id = ++stretch
        try {
            engine?.listen(Events(id))
        } catch (_: RuntimeException) {
            release()
            onProblem("Couldn't start the microphone")
        }
    }

    private inner class Events(private val id: Int) : SpeechEvents {
        private val current get() = id == stretch && phase != Phase.IDLE

        override fun onLevel(rmsdB: Float) {
            // Recognizers report roughly -2 (silence) to 10 dB.
            if (current && phase == Phase.RECORDING) level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        }

        override fun onPartial(text: String) {
            if (current) partial = text
        }

        override fun onWords(text: String) {
            if (!current) return
            val words = text.ifBlank { partial }
            if (words.isNotBlank()) {
                pieces += words
                quietStretches = 0
            } else {
                quietStretches++
            }
            partial = ""
            if (phase == Phase.FINISHING) complete() else listenAgain()
        }

        override fun onError(error: Int) {
            if (!current) return
            if (phase == Phase.FINISHING) return complete()
            // A pause with nothing said ends a stretch as an error, and a service still
            // winding down the last stretch can refuse the next one; keep listening.
            if (error in KEEP_LISTENING_ERRORS) {
                if (partial.isNotBlank()) pieces += partial
                partial = ""
                quietStretches++
                return listenAgain()
            }
            val heard = VoiceText.join(pieces, partial)
            release()
            if (heard.isNotBlank()) onText(heard)
            onProblem(problemFor(error))
        }
    }

    private fun listenAgain() {
        // A recognizer that ends every stretch at once would otherwise spin forever.
        if (quietStretches > MAX_QUIET_STRETCHES) {
            val heard = VoiceText.join(pieces, partial)
            release()
            if (heard.isNotBlank()) onText(heard) else onProblem(NOTHING_HEARD)
            return
        }
        val id = ++stretch
        // Off the recognizer's own callback, so it can be torn down cleanly.
        scope.launch {
            delay(restartDelayMs)
            if (id == stretch && phase == Phase.RECORDING) listen()
        }
    }

    private fun complete() {
        if (phase == Phase.IDLE) return
        val text = VoiceText.join(pieces, partial)
        release()
        if (text.isBlank()) onProblem(NOTHING_HEARD) else onText(text)
    }

    private fun release() {
        stretch++
        finishing?.cancel()
        finishing = null
        engine?.destroy()
        engine = null
        level = 0f
        phase = Phase.IDLE
    }

    private fun problemFor(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow the microphone to talk"
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "No connection for speech. Try again."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Microphone is busy. Try again."
        else -> NOTHING_HEARD
    }

    companion object {
        const val FINISH_WAIT_MS = 4_000L
        const val RESTART_DELAY_MS = 250L
        private val KEEP_LISTENING_ERRORS = setOf(
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
        )
        // About two minutes of silence on most phones, or a few seconds of a broken recognizer.
        const val MAX_QUIET_STRETCHES = 20
        const val NOTHING_HEARD = "Didn't catch that. Try again."
    }
}

internal object VoiceText {
    /** The stretches of one recording as one message. */
    fun join(pieces: List<String>, partial: String = ""): String =
        (pieces + partial).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")

    /** Adds [transcript] after what is already in the box, never replacing it. */
    fun appendTo(existing: String, transcript: String): String = when {
        existing.isBlank() -> transcript
        existing.last().isWhitespace() -> existing + transcript
        else -> "$existing $transcript"
    }
}

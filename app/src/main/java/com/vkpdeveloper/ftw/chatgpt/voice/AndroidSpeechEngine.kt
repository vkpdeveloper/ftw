package com.vkpdeveloper.ftw.chatgpt.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.vkpdeveloper.ftw.assistant.OnDeviceSpeech

/**
 * The phone's recognizer, picked the way the assistant picks it: on-device
 * when the language pack is installed, the default speech service otherwise
 * or when on-device turns out not to work. A fresh recognizer per stretch,
 * since some services refuse to listen again from inside their own results.
 */
internal class AndroidSpeechEngine(private val context: Context) : SpeechEngine {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var onDevice: Boolean? = null
    private var events: SpeechEvents? = null

    override fun listen(events: SpeechEvents) {
        this.events = events
        val language = OnDeviceSpeech.language()
        val installed = OnDeviceSpeech.cached(context, language)
        if (onDevice == null && installed == null && OnDeviceSpeech.preferred(context, null) && Build.VERSION.SDK_INT >= 33) {
            // First time for this language: find out, but never wait long for the answer.
            val fallback = Runnable { decide(events, language, false) }
            main.postDelayed(fallback, CHECK_WAIT_MS)
            OnDeviceSpeech.check(context, language) { ready ->
                main.removeCallbacks(fallback)
                decide(events, language, ready)
            }
            return
        }
        if (onDevice == null) onDevice = OnDeviceSpeech.preferred(context, installed)
        begin(events, language)
    }

    private fun decide(events: SpeechEvents, language: String, ready: Boolean) {
        if (this.events !== events || onDevice != null) return
        onDevice = ready
        begin(events, language)
    }

    private fun begin(events: SpeechEvents, language: String) {
        recognizer?.destroy()
        val speech = OnDeviceSpeech.recognizer(context, onDevice == true)
        recognizer = speech
        speech.setRecognitionListener(Listener(events, speech, language))
        speech.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                // Asks for longer pauses before a stretch ends. Many services ignore it,
                // which is why Dictation listens again after each stretch.
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3_000L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3_000L),
        )
    }

    override fun stop() {
        recognizer?.stopListening()
    }

    override fun destroy() {
        events = null
        main.removeCallbacksAndMessages(null)
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
    }

    private inner class Listener(
        private val events: SpeechEvents,
        private val speech: SpeechRecognizer,
        private val language: String,
    ) : RecognitionListener {
        private val live get() = recognizer === speech && this@AndroidSpeechEngine.events === events

        override fun onRmsChanged(rmsdB: Float) {
            if (live) events.onLevel(rmsdB)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (live) events.onPartial(partialResults.firstResult())
        }

        override fun onResults(results: Bundle?) {
            if (live) events.onWords(results.firstResult())
        }

        override fun onError(error: Int) {
            if (!live) return
            if (onDevice == true && error in OnDeviceSpeech.fallbackErrors) {
                OnDeviceSpeech.remember(context, language, false)
                onDevice = false
                begin(events, language)
                return
            }
            events.onError(error)
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun Bundle?.firstResult(): String =
        this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private companion object {
        const val CHECK_WAIT_MS = 1_500L
    }
}

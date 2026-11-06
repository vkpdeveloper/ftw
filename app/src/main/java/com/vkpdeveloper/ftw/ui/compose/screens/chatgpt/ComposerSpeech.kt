package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vkpdeveloper.ftw.ai.voice.VoiceLanguages
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage

/**
 * Speech into the chat composer (C17). Words land in the field as they are
 * heard, after whatever was typed; nothing is sent until the user taps send.
 * A pause or a second tap stops it.
 */
internal class ComposerSpeech(private val context: Context, private val onText: (String) -> Unit) {
    var listening by mutableStateOf(false)
        private set
    private var recognizer: SpeechRecognizer? = null
    private var typed = ""

    fun start(typedSoFar: String) {
        stop()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            FtwToast.show(context, ToastMessage("Speech isn't available. Try the keyboard's mic."))
            return
        }
        typed = typedSoFar.trimEnd().let { if (it.isEmpty()) "" else "$it " }
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, VoiceLanguages.main(context))
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .let { VoiceLanguages.addTo(it, context) }
        val speech = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull() ?: return
        speech.setRecognitionListener(Listener(speech))
        recognizer = speech
        listening = true
        runCatching { speech.startListening(request) }.onFailure { stop() }
    }

    fun stop() {
        recognizer?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        recognizer = null
        listening = false
    }

    private fun heard(results: Bundle?): String? =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf(String::isNotBlank)

    /** Ignores a recognizer that was already replaced or stopped. */
    private inner class Listener(private val owner: SpeechRecognizer) : RecognitionListener {
        private val current get() = recognizer === owner

        override fun onPartialResults(partialResults: Bundle?) {
            if (current) heard(partialResults)?.let { onText(typed + it) }
        }

        override fun onResults(results: Bundle?) {
            if (!current) return
            heard(results)?.let { onText(typed + it) }
            stop()
        }

        override fun onError(error: Int) {
            if (!current) return
            stop()
            val message = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that"
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    "Speech needs a connection. Try the keyboard's mic."
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Microphone is busy"
                else -> "Speech stopped. Try the keyboard's mic."
            }
            FtwToast.show(context, ToastMessage(message))
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}

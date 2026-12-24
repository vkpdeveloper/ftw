package com.vkpdeveloper.ftw.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.BuildConfig
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job

/**
 * The phone's microphone for the assistant. [EarTurn] decides how a listen
 * goes; this gives it Android's recognizer, keeps other sound quiet
 * meanwhile, and lets go of both however it ends. Main thread only.
 */
internal class PhoneEar(context: Context, scope: CoroutineScope) : AssistantEar {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    /** Exclusive: notification sounds are held back too, or the microphone would hear them. */
    private val quiet = TransientFocus(this.context, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
    private val script = if (BuildConfig.DEBUG) ScriptedSpeech(File(this.context.filesDir, "assistant_voice_demo")) else null
    private var turn: EarTurn? = null

    init {
        // A forgotten cancel must not leave the microphone open or the music paused.
        scope.coroutineContext.job.invokeOnCompletion { main.post(::cancel) }
    }

    /** Whether anything on this phone can turn speech into words. */
    val canListen get() = script?.isOn == true || OnDeviceSpeech.canListen(context)

    override fun listen(hints: AssistantTools.SpeechHints, shortAnswer: Boolean, events: AssistantEar.Events) {
        turn?.cancel()
        val scripted = script?.takeIf { it.isOn }
        val blocked = if (scripted == null) blocked() else null
        if (blocked == null) quiet.take() else quiet.give()
        val turn = EarTurn(scripted ?: PhoneSpeech(context, hints), MainClock(), shortAnswer, events) { over() }
        this.turn = turn
        turn.start(blocked)
    }

    override fun finish() {
        turn?.finish()
    }

    override fun cancel() {
        turn?.cancel()
        turn = null
        quiet.give()
    }

    private fun over() {
        turn = null
        quiet.give()
        OnDeviceSpeech.refresh(context)
    }

    private fun blocked(): String? = when {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED -> EarTurn.NO_PERMISSION
        !OnDeviceSpeech.canListen(context) -> EarTurn.NO_RECOGNIZER
        else -> null
    }
}

/** Android's recognizer: the on-device one or the phone's own speech service. */
private class PhoneSpeech(
    private val context: Context,
    private val hints: AssistantTools.SpeechHints,
) : SpeechSource {
    private val language = OnDeviceSpeech.language()
    private var recognizer: SpeechRecognizer? = null

    override fun chooseOnDevice(answer: (Boolean) -> Unit) = OnDeviceSpeech.choose(context, language, answer)

    override fun start(onDevice: Boolean, report: SpeechSource.Report) {
        destroy()
        val speech = OnDeviceSpeech.recognizer(context, onDevice)
        recognizer = speech
        speech.setRecognitionListener(Listener(report, onDevice))
        speech.startListening(request(onDevice))
    }

    override fun stop() {
        recognizer?.stopListening()
    }

    override fun destroy() {
        // Also stops listening. Before Android 12 it throws if the service was never bound.
        recognizer?.let { runCatching { it.destroy() } }
        recognizer = null
    }

    override fun onDeviceFailed(sure: Boolean) = OnDeviceSpeech.failed(context, language, sure)

    private fun request(onDevice: Boolean): Intent {
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            // Google's counts this from when the microphone opens, not only after words, so a short
            // one cuts off anyone who thinks first. EarTurn notices the end of the talking itself.
            // These must be Int: Google's reads a Long as 0 and ignores it.
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, EarTurn.NO_WORDS_MS.toInt())
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1_500)
        if (Build.VERSION.SDK_INT >= 33)
            request.putStringArrayListExtra(
                RecognizerIntent.EXTRA_BIASING_STRINGS,
                ArrayList(hints.forRecognizer(onDevice)),
            )
        return request
    }

    private class Listener(private val report: SpeechSource.Report, private val onDevice: Boolean) : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = report.onOpen()
        override fun onBeginningOfSpeech() {
            if (onDevice) OnDeviceSpeech.worked()
            report.onSpeech()
        }

        override fun onRmsChanged(rmsdB: Float) = report.onLevel(rmsdB)
        override fun onEndOfSpeech() = report.onSpeechEnd()
        override fun onError(error: Int) = report.onError(error)

        override fun onPartialResults(partialResults: Bundle?) =
            report.onWords(
                SpokenWords.withUnsure(
                    sure = partialResults.texts(SpeechRecognizer.RESULTS_RECOGNITION).firstOrNull().orEmpty(),
                    unsure = partialResults.texts(UNSURE_WORDS).firstOrNull().orEmpty(),
                )
            )

        override fun onResults(results: Bundle?) =
            report.onResults(results.texts(SpeechRecognizer.RESULTS_RECOGNITION))

        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        private fun Bundle?.texts(key: String): List<String> = this?.getStringArrayList(key).orEmpty().filterNotNull()
    }

    private companion object {
        const val UNSURE_WORDS = "android.speech.extra.UNSTABLE_TEXT"
    }
}

private class MainClock : EarClock {
    private val main = Handler(Looper.getMainLooper())

    override fun now() = SystemClock.uptimeMillis()

    override fun wake(ms: Long, then: () -> Unit) {
        sleep()
        main.postDelayed(then, ms)
    }

    override fun sleep() = main.removeCallbacksAndMessages(null)
}

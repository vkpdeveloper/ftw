package com.vkpdeveloper.ftw.ai.capture

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.QuickAi
import com.vkpdeveloper.ftw.ai.QuickEvent
import com.vkpdeveloper.ftw.ai.SendField
import com.vkpdeveloper.ftw.ai.voice.VoiceLanguages
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheetInPlace
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastHost
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Capture (N55): the mic opens for one sentence, it's filed where it belongs,
 * and one toast says where it went. No chat. Without a mic (or speech on the
 * phone) the same sheet takes typing.
 */
class CaptureActivity : ComponentActivity() {
    private var words by mutableStateOf("")
    private var status by mutableStateOf("")
    private var typing by mutableStateOf(false)
    private var saving by mutableStateOf(false)
    private var recognizer: SpeechRecognizer? = null
    private var timeout: Job? = null
    private val shown = MutableTransitionState(false).apply { targetState = true }

    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else typeInstead("")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        typing = intent.getBooleanExtra(EXTRA_TYPE, false)
        setContent {
            FtwTheme(darkTheme = true) {
                LaunchedEffect(shown.isIdle, shown.currentState) {
                    if (shown.isIdle && !shown.currentState) finish()
                }
                BackHandler { close() }
                AnimatedVisibility(visibleState = shown, enter = EnterTransition.None, exit = ExitTransition.None) {
                    FtwSheetInPlace(title = "Capture", onDismiss = ::close) {
                        if (typing) {
                            if (status.isNotEmpty()) FtwText(
                                text = status,
                                style = FtwTheme.typography.textSmall,
                                color = dimColor(),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                            )
                            SendField(
                                value = words,
                                hint = "A task, a spend, a note...",
                                // One sentence: Enter on a hardware keyboard files it too.
                                onValueChange = { value ->
                                    if ('\n' in value) {
                                        if (value.isNotBlank() && !saving) file(value.replace('\n', ' '))
                                    } else {
                                        words = value.take(MAX_LENGTH)
                                    }
                                },
                                onSend = { if (words.isNotBlank() && !saving) file(words) },
                            )
                        } else {
                            FtwText(
                                text = words.ifEmpty { " " },
                                style = FtwTheme.typography.textLarge,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                            )
                            FtwText(
                                text = status,
                                style = FtwTheme.typography.textSmall,
                                color = dimColor(),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                ToastHost()
            }
        }
        if (!typing) start()
    }

    private fun start() {
        when {
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                microphone.launch(Manifest.permission.RECORD_AUDIO)
            !SpeechRecognizer.isRecognitionAvailable(this) -> typeInstead("Speech isn't available on this phone. Type instead.")
            else -> listen()
        }
    }

    private fun listen() {
        stopSpeech()
        status = "Listening..."
        val speech = runCatching { SpeechRecognizer.createSpeechRecognizer(this) }.getOrNull()
            ?: return typeInstead("Couldn't start the microphone. Type instead.")
        recognizer = speech
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onEndOfSpeech() {
                status = "Saving..."
            }

            override fun onPartialResults(partialResults: Bundle?) {
                best(partialResults)?.let { words = it }
            }

            override fun onResults(results: Bundle?) {
                val heard = best(results) ?: words
                stopSpeech()
                if (heard.isBlank()) typeInstead("Didn't catch that. Type it instead.") else file(heard)
            }

            override fun onError(error: Int) {
                stopSpeech()
                if (words.isNotBlank()) file(words) else typeInstead("Didn't catch that. Type it instead.")
            }
        })
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .let { VoiceLanguages.addTo(it, this) }
        runCatching { speech.startListening(request) }.onFailure {
            return typeInstead("Couldn't start the microphone. Type instead.")
        }
        timeout = lifecycleScope.launch {
            delay(LISTEN_LIMIT_MS)
            recognizer?.stopListening()
        }
    }

    private fun best(results: Bundle?) =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    private fun typeInstead(reason: String) {
        stopSpeech()
        status = reason
        typing = true
    }

    private fun file(sentence: String) {
        val text = sentence.trim()
        val route = CaptureRouter.route(text) ?: return close()
        words = text
        saving = true
        status = "Saving..."
        lifecycleScope.launch {
            try {
                val saver = CaptureSaver(this@CaptureActivity)
                if (route is Capture.Unsure || route is Capture.Remember) {
                    val pick = pick(text, route)
                    if (pick != null) saver.save(pick, text) else saver.save(route)
                } else {
                    saver.save(route)
                }
                close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                saving = false
                FtwToast.show(this@CaptureActivity, ToastMessage(e.message ?: "Couldn't save that"))
                typeInstead("Couldn't save that. Try again.")
            }
        }
    }

    /** The Quick model's pick, or null when AI can't run or the reply isn't usable. */
    private suspend fun pick(text: String, route: Capture): CapturePick? {
        val ai = QuickAi(this, AiSurface.CAPTURE)
        if (ai.unavailable() != null) return null
        val hint = if (route is Capture.Remember) "\nThey said \"remember\", so this is a fact to recall." else ""
        val reply = StringBuilder()
        return runCatching {
            ai.ask(
                instructions = CaptureRouter.instructions + hint,
                input = listOf(CodexInputItem.Message("user", text)),
                cacheKey = "ftw-quick-capture",
            ).collect { event -> if (event is QuickEvent.Text) reply.append(event.delta) }
            CaptureRouter.pick(reply.toString())
        }.getOrNull()
    }

    private fun stopSpeech() {
        timeout?.cancel()
        recognizer?.run {
            cancel()
            destroy()
        }
        recognizer = null
    }

    private fun close() {
        stopSpeech()
        shown.targetState = false
    }

    override fun onPause() {
        // The mic never stays open behind another app.
        if (!saving && recognizer != null) typeInstead("")
        super.onPause()
    }

    override fun onDestroy() {
        stopSpeech()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TYPE = "type"
        private const val MAX_LENGTH = 500
        private const val LISTEN_LIMIT_MS = 15_000L

        fun intent(context: Context, type: Boolean = false): Intent =
            Intent(context, CaptureActivity::class.java)
                .putExtra(EXTRA_TYPE, type)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

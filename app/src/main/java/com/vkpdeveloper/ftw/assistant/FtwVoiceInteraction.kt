package com.vkpdeveloper.ftw.assistant

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import androidx.core.content.edit
import com.vkpdeveloper.ftw.ai.AiGate

/**
 * FTW as the phone's assistant, with the screen (N02, N18). Android only
 * passes what is on screen to a voice interaction service, so the corner
 * swipe lands here, opens the assistant bar at once, and hands the screen
 * over when it arrives.
 */
class FtwVoiceInteractionService : VoiceInteractionService()

class FtwVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = FtwVoiceSession(this)
}

/**
 * Has no window: the bar is [AssistantActivity]. It waits for the screen
 * (it comes within about 100 ms) because the screen also says whether home
 * is in front, and over home the bar opens as the dock. With no screen (a
 * secure window, or "Use text from screen" off) it opens after [OPEN_WAIT_MS].
 */
private class FtwVoiceSession(context: Context) : VoiceInteractionSession(context) {
    private val handler = Handler(Looper.getMainLooper())
    private var opened = false
    private val openWithout = Runnable { open(DockHandoff.homeWasInFront()) }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        handler.removeCallbacks(openWithout)
        opened = false
        ScreenContext.latest.value = null
        if (!AiGate.isOn(context)) {
            hide()
            return
        }
        if (showFlags and SHOW_WITH_ASSIST != 0) handler.postDelayed(openWithout, OPEN_WAIT_MS)
        else {
            open(DockHandoff.homeWasInFront())
            hide()
        }
    }

    @Deprecated("Still what the system calls for the focused app on every version we support.")
    override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) {
        ScreenContext.latest.value = runCatching { ScreenContext.capture(context, structure, content) }.getOrNull()
        val top = structure?.activityComponent?.packageName
        open(if (top != null) top == context.packageName && DockHandoff.homePage else DockHandoff.homeWasInFront())
        hide()
    }

    override fun onAssistStructureFailure(failure: Throwable) {
        open(false)
        hide()
    }

    override fun onHide() {
        handler.removeCallbacks(openWithout)
        super.onHide()
    }

    private fun open(overHome: Boolean) {
        if (opened) return
        opened = true
        handler.removeCallbacks(openWithout)
        startAssistantActivity(
            Intent(context, AssistantActivity::class.java)
                .putExtra(AssistantActivity.EXTRA_OVER_HOME, overHome)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
    }

    private companion object {
        const val OPEN_WAIT_MS = 500L
    }
}

/**
 * Android makes an assistant's speech recognizer the phone's default one,
 * for every app. This one hands each request to the recognizer the phone had
 * before ([PhoneRecognizer]), so choosing FTW changes nothing for voice
 * typing elsewhere.
 */
class FtwRecognitionService : RecognitionService() {
    private var inner: SpeechRecognizer? = null

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        listener ?: return
        val target = PhoneRecognizer.component(this)
        if (recognizerIntent == null || target == null) {
            runCatching { listener.error(SpeechRecognizer.ERROR_CLIENT) }
            return
        }
        release()
        inner = runCatching {
            SpeechRecognizer.createSpeechRecognizer(this, target).apply {
                setRecognitionListener(Relay(listener))
                startListening(recognizerIntent)
            }
        }.getOrElse {
            runCatching { listener.error(SpeechRecognizer.ERROR_CLIENT) }
            null
        }
    }

    override fun onStopListening(listener: Callback?) {
        inner?.stopListening()
    }

    override fun onCancel(listener: Callback?) = release()

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    private fun release() {
        inner?.cancel()
        inner?.destroy()
        inner = null
    }

    /** Passes everything back; a caller that went away just drops it. */
    private class Relay(private val callback: Callback) : RecognitionListener {
        private inline fun send(block: () -> Unit) {
            runCatching(block)
        }

        override fun onReadyForSpeech(params: Bundle?) = send { callback.readyForSpeech(params ?: Bundle()) }
        override fun onBeginningOfSpeech() = send { callback.beginningOfSpeech() }
        override fun onRmsChanged(rmsdB: Float) = send { callback.rmsChanged(rmsdB) }
        override fun onBufferReceived(buffer: ByteArray?) = send { buffer?.let(callback::bufferReceived) }
        override fun onEndOfSpeech() = send { callback.endOfSpeech() }
        override fun onError(error: Int) = send { callback.error(error) }
        override fun onResults(results: Bundle?) = send { callback.results(results ?: Bundle()) }
        override fun onPartialResults(partialResults: Bundle?) = send { callback.partialResults(partialResults ?: Bundle()) }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onSegmentResults(segmentResults: Bundle) = send {
            if (Build.VERSION.SDK_INT >= 33) callback.segmentResults(segmentResults)
        }

        override fun onEndOfSegmentedSession() = send {
            if (Build.VERSION.SDK_INT >= 33) callback.endOfSegmentedSession()
        }
    }
}

/** The speech recognizer that isn't FTW's: the one the phone had, or the best one installed. */
internal object PhoneRecognizer {
    private const val SETTING = "voice_recognition_service"
    private const val KEY = "ASSISTANT_PHONE_RECOGNIZER"
    private val PREFERRED = listOf(
        "com.google.android.tts",
        "com.google.android.googlequicksearchbox",
        "com.google.android.as",
    )

    /** Notes the phone's recognizer while it is still someone else's, so it can be found later. */
    fun remember(context: Context) {
        val current = current(context) ?: return
        if (current.packageName == context.packageName) return
        prefs(context).edit { putString(KEY, current.flattenToString()) }
    }

    fun component(context: Context): ComponentName? {
        current(context)?.takeIf { it.packageName != context.packageName }?.let { return it }
        val installed = runCatching {
            context.packageManager
                .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
                .filter { it.packageName != context.packageName }
        }.getOrDefault(emptyList())
        prefs(context).getString(KEY, null)?.let(ComponentName::unflattenFromString)
            ?.takeIf { it in installed }
            ?.let { return it }
        return installed.minByOrNull { PREFERRED.indexOf(it.packageName).let { i -> if (i < 0) Int.MAX_VALUE else i } }
    }

    private fun current(context: Context): ComponentName? =
        Settings.Secure.getString(context.contentResolver, SETTING)
            ?.takeIf { it.isNotBlank() }
            ?.let(ComponentName::unflattenFromString)

    private fun prefs(context: Context) = context.getSharedPreferences("com.vkpdeveloper.ftw", Context.MODE_PRIVATE)
}

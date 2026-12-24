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
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import com.vkpdeveloper.ftw.ai.AiGate

/**
 * FTW as the phone's assistant, with the screen (N02, N18). Android only
 * passes what is on screen to a voice interaction service, so the corner
 * swipe lands here, opens the assistant bar at once, and hands the screen
 * over when it arrives.
 */
class FtwVoiceInteractionService : VoiceInteractionService() {
    /** Picked as the phone's assistant, or started again after a restart or an update. */
    override fun onReady() {
        super.onReady()
        PhoneAssistant.sync(this)
    }

    /** Another assistant was picked. Often Android ends the app instead, and its next start notices. */
    override fun onShutdown() {
        PhoneAssistant.sync(this)
        super.onShutdown()
    }
}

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
    /** What the bar could see, in case it is asked for again while open. */
    private var seenBefore: ScreenSnapshot? = null
    private val openWithout = Runnable { open(DockHandoff.homeWasInFront()) }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        handler.removeCallbacks(openWithout)
        opened = false
        seenBefore = ScreenContext.latest.value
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
        val top = structure?.activityComponent
        // The bar is open already and only sees itself: what it saw before still holds.
        val again = top?.className == AssistantActivity::class.java.name
        ScreenContext.latest.value =
            if (again) seenBefore else runCatching { ScreenContext.capture(context, structure, content) }.getOrNull()
        open(if (top != null && !again) top.packageName == context.packageName && DockHandoff.homePage else DockHandoff.homeWasInFront())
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
        // Doesn't clear the task: a bar that is still open keeps its question and listens again.
        val bar = AssistantActivity.intent(context).putExtra(AssistantActivity.EXTRA_OVER_HOME, overHome)
        if (Build.VERSION.SDK_INT >= 26) startAssistantActivity(bar) else context.startActivity(bar)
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
        try {
            val speech = SpeechRecognizer.createSpeechRecognizer(this, target)
            inner = speech
            speech.setRecognitionListener(Relay(listener, speech))
            speech.startListening(recognizerIntent)
        } catch (_: RuntimeException) {
            release()
            runCatching { listener.error(SpeechRecognizer.ERROR_CLIENT) }
        }
    }

    /** Apps ask this before offering a language; unanswered, Android tells them it can't be checked. */
    @RequiresApi(33)
    override fun onCheckRecognitionSupport(recognizerIntent: Intent, supportCallback: SupportCallback) {
        val target = PhoneRecognizer.component(this)
            ?: return super.onCheckRecognitionSupport(recognizerIntent, supportCallback)
        val asked = SpeechRecognizer.createSpeechRecognizer(this, target)
        val limit = Handler(Looper.getMainLooper())
        var answered = false
        fun answer(send: () -> Unit) {
            if (answered) return
            answered = true
            limit.removeCallbacksAndMessages(null)
            asked.destroy()
            // The app may be gone by now.
            runCatching(send)
        }
        // The phone's recognizer can go away without ever answering.
        limit.postDelayed({ answer { supportCallback.onError(SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT) } }, CHECK_LIMIT_MS)
        asked.checkRecognitionSupport(
            recognizerIntent,
            mainExecutor,
            object : RecognitionSupportCallback {
                override fun onSupportResult(support: RecognitionSupport) = answer { supportCallback.onSupportResult(support) }
                override fun onError(error: Int) = answer { supportCallback.onError(error) }
            },
        )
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
        // Also stops listening. Before Android 12 it throws if the service was never bound.
        inner?.let { runCatching { it.destroy() } }
        inner = null
    }

    /**
     * Passes everything back, and lets go of the phone's recognizer once it is
     * done or the calling app is gone, so the microphone can't stay open.
     */
    private inner class Relay(
        private val callback: Callback,
        private val speech: SpeechRecognizer,
    ) : RecognitionListener {
        private fun send(ends: Boolean = false, block: () -> Unit) {
            // Words still on their way from a listen that has been replaced.
            if (inner !== speech) return
            if (ends) release()
            runCatching(block).onFailure { release() }
        }

        override fun onReadyForSpeech(params: Bundle?) = send { callback.readyForSpeech(params ?: Bundle()) }
        override fun onBeginningOfSpeech() = send { callback.beginningOfSpeech() }
        override fun onRmsChanged(rmsdB: Float) = send { callback.rmsChanged(rmsdB) }
        override fun onBufferReceived(buffer: ByteArray?) = send { buffer?.let(callback::bufferReceived) }
        override fun onEndOfSpeech() = send { callback.endOfSpeech() }
        override fun onError(error: Int) = send(ends = true) { callback.error(error) }
        override fun onResults(results: Bundle?) = send(ends = true) { callback.results(results ?: Bundle()) }
        override fun onPartialResults(partialResults: Bundle?) = send { callback.partialResults(partialResults ?: Bundle()) }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onSegmentResults(segmentResults: Bundle) = send {
            if (Build.VERSION.SDK_INT >= 33) callback.segmentResults(segmentResults)
        }

        override fun onEndOfSegmentedSession() = send(ends = true) {
            if (Build.VERSION.SDK_INT >= 33) callback.endOfSegmentedSession()
        }

        override fun onLanguageDetection(results: Bundle) = send {
            if (Build.VERSION.SDK_INT >= 34) callback.languageDetection(results)
        }
    }

    private companion object {
        const val CHECK_LIMIT_MS = 5_000L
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
        if (forwards(current)) return
        prefs(context).edit { putString(KEY, current.flattenToString()) }
    }

    fun component(context: Context): ComponentName? {
        current(context)?.takeIf { !forwards(it) }?.let { return it }
        val installed = runCatching {
            context.packageManager
                .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
                .filter { !forwards(it) }
        }.getOrDefault(emptyList())
        prefs(context).getString(KEY, null)?.let(ComponentName::unflattenFromString)
            ?.takeIf { it in installed }
            ?.let { return it }
        return installed.minByOrNull { PREFERRED.indexOf(it.packageName).let { i -> if (i < 0) Int.MAX_VALUE else i } }
    }

    /**
     * By class, not package: with a debug build next to the released one, each
     * would otherwise hand the microphone to the other forever.
     */
    private fun forwards(component: ComponentName) = component.className == FtwRecognitionService::class.java.name

    private fun current(context: Context): ComponentName? =
        Settings.Secure.getString(context.contentResolver, SETTING)
            ?.takeIf { it.isNotBlank() }
            ?.let(ComponentName::unflattenFromString)

    private fun prefs(context: Context) = context.getSharedPreferences("com.vkpdeveloper.ftw", Context.MODE_PRIVATE)
}

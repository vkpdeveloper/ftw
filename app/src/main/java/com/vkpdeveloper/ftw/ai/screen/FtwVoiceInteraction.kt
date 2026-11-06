package com.vkpdeveloper.ftw.ai.screen

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * FTW as the phone's digital assistant (N02, A29). Holding the power or home
 * button opens [ScreenAskActivity]; the system hands over what's on screen
 * only at that moment, and only when "Use text from screen" is on in the
 * phone's assistant settings.
 */
class FtwVoiceInteractionService : VoiceInteractionService() {
    companion object {
        private val COMPONENTS = listOf(
            FtwVoiceInteractionService::class.java,
            FtwVoiceSessionService::class.java,
            FtwRecognitionService::class.java,
            com.vkpdeveloper.ftw.ai.voice.AskEntryActivity::class.java,
            com.vkpdeveloper.ftw.ai.voice.AskTileService::class.java,
        )

        /** Off with AI off, so FTW doesn't show up as an assistant choice at all. */
        fun sync(context: Context, enabled: Boolean) {
            val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            COMPONENTS.forEach { cls ->
                val component = ComponentName(context, cls)
                runCatching {
                    if (context.packageManager.getComponentEnabledSetting(component) != state) {
                        context.packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
                    }
                }
            }
        }

        /** Whether FTW is the phone's assistant right now. */
        fun isActive(context: Context): Boolean =
            runCatching { isActiveService(context, ComponentName(context, FtwVoiceInteractionService::class.java)) }
                .getOrDefault(false)
    }
}

class FtwVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = FtwVoiceSession(this)
}

/**
 * Has no window of its own: it waits briefly for the screen, then starts the
 * sheet and hides. Without screen data (secure window, setting off, timeout)
 * the sheet opens without it.
 */
private class FtwVoiceSession(context: Context) : VoiceInteractionSession(context) {
    private val handler = Handler(Looper.getMainLooper())
    private var opened = false
    private val withoutScreen = Runnable { open(null) }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        opened = false
        if (showFlags and SHOW_WITH_ASSIST != 0) handler.postDelayed(withoutScreen, ASSIST_WAIT_MS) else open(null)
    }

    @Deprecated("Still what the system calls for the focused activity on every version we support.")
    override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) {
        open(runCatching { ScreenContext.capture(context, structure, content) }.getOrNull())
    }

    override fun onAssistStructureFailure(failure: Throwable) = open(null)

    override fun onHide() {
        handler.removeCallbacks(withoutScreen)
        super.onHide()
    }

    private fun open(snapshot: ScreenSnapshot?) {
        if (opened) return
        opened = true
        handler.removeCallbacks(withoutScreen)
        // On the lock screen there's no screen to ask about: the spoken assistant
        // opens instead, and decides whether to answer or ask to unlock (N57).
        val intent = if (com.vkpdeveloper.ftw.ai.voice.LockScreen.locked(context)) {
            com.vkpdeveloper.ftw.assistant.AssistantActivity.intent(context, talk = true)
        } else {
            ScreenContext.hand(snapshot)
            Intent(context, ScreenAskActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        startAssistantActivity(intent)
        hide()
    }

    private companion object {
        const val ASSIST_WAIT_MS = 1500L
    }
}

/**
 * Android only lists an assistant that names a speech recognizer. FTW's own
 * voice uses the phone's recognizer, so this one politely declines.
 */
class FtwRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        runCatching { listener?.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY) }
    }

    override fun onCancel(listener: Callback?) = Unit

    override fun onStopListening(listener: Callback?) = Unit
}

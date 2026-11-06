package com.vkpdeveloper.ftw.ai

import android.content.Context
import android.content.SharedPreferences
import com.vkpdeveloper.ftw.ai.capture.CaptureSaver
import com.vkpdeveloper.ftw.ai.screen.FtwVoiceInteractionService
import com.vkpdeveloper.ftw.ai.text.SelectedTextActivity
import com.vkpdeveloper.ftw.chatgpt.share.ShareToFtwActivity

/**
 * Keeps FTW's entries in other apps' menus, and FTW as an assistant choice,
 * in step with the AI switch, so people with AI off never see them anywhere.
 */
object AiSurfaces {
    // Held strongly: SharedPreferences only keeps a weak reference to listeners.
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun start(context: Context) {
        val app = context.applicationContext
        CaptureSaver.registerUndo()
        sync(app)
        if (listener != null) return
        val file = app.getSharedPreferences("com.vkpdeveloper.ftw", Context.MODE_PRIVATE)
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "AI_MODE" || key == "CHAT_GPT_ENABLED") sync(app)
        }.also(file::registerOnSharedPreferenceChangeListener)
    }

    fun sync(context: Context) {
        val on = AiGate.isOn(context)
        SelectedTextActivity.sync(context, on)
        ShareToFtwActivity.sync(context, on)
        FtwVoiceInteractionService.sync(context, on)
        com.vkpdeveloper.ftw.ai.voice.AskShortcuts.sync(context, on)
    }
}

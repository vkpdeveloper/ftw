package com.vkpdeveloper.ftw.ai

import android.content.Context
import android.content.SharedPreferences
import com.vkpdeveloper.ftw.ai.text.SelectedTextActivity
import com.vkpdeveloper.ftw.assistant.PhoneAssistant
import com.vkpdeveloper.ftw.data.Prefs

/**
 * Keeps ftw's entries in other apps' menus, and ftw as an assistant choice,
 * in step with the AI level: "Ask" and "Rewrite" need On, the assistant
 * needs AI not Off.
 */
object AiSurfaces {
    // Held strongly: SharedPreferences only keeps a weak reference to listeners.
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun start(context: Context) {
        val app = context.applicationContext
        sync(app)
        if (listener != null) return
        // The level falls back to the chat switch until it is first set, so both keys matter.
        val file = app.getSharedPreferences("com.vkpdeveloper.ftw", Context.MODE_PRIVATE)
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == Prefs.AI_MODE || key == "CHAT_GPT_ENABLED") sync(app)
        }.also(file::registerOnSharedPreferenceChangeListener)
    }

    private fun sync(context: Context) {
        SelectedTextActivity.sync(context)
        PhoneAssistant.sync(context)
    }
}

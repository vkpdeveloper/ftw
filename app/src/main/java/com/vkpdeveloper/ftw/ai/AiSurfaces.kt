package com.vkpdeveloper.ftw.ai

import android.content.Context
import android.content.SharedPreferences
import com.vkpdeveloper.ftw.ai.text.SelectedTextActivity
import com.vkpdeveloper.ftw.data.Prefs

/**
 * Keeps ftw's entries in other apps' menus in step with the AI level, so
 * nobody below On sees "Ask" or "Rewrite" anywhere.
 */
object AiSurfaces {
    // Held strongly: SharedPreferences only keeps a weak reference to listeners.
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun start(context: Context) {
        val app = context.applicationContext
        SelectedTextActivity.sync(app)
        if (listener != null) return
        // The level falls back to the chat switch until it is first set, so both keys matter.
        val file = app.getSharedPreferences("com.vkpdeveloper.ftw", Context.MODE_PRIVATE)
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == Prefs.AI_MODE || key == "CHAT_GPT_ENABLED") SelectedTextActivity.sync(app)
        }.also(file::registerOnSharedPreferenceChangeListener)
    }
}

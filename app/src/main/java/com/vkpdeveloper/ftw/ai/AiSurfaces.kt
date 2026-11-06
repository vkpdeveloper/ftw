package com.vkpdeveloper.ftw.ai

import android.content.Context
import android.content.SharedPreferences
import com.vkpdeveloper.ftw.ai.text.SelectedTextActivity
import com.vkpdeveloper.ftw.data.Prefs

/**
 * Keeps FTW's entries in other apps' menus in step with the chat switch, so
 * people with AI off never see "Ask FTW" anywhere.
 */
object AiSurfaces {
    // Held strongly: SharedPreferences only keeps a weak reference to listeners.
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun start(context: Context) {
        val app = context.applicationContext
        sync(app)
        if (listener != null) return
        val file = app.getSharedPreferences("com.vkpdeveloper.ftw", Context.MODE_PRIVATE)
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "CHAT_GPT_ENABLED") sync(app)
        }.also(file::registerOnSharedPreferenceChangeListener)
    }

    fun sync(context: Context) {
        SelectedTextActivity.sync(context, Prefs(context).chatGptEnabled)
    }
}

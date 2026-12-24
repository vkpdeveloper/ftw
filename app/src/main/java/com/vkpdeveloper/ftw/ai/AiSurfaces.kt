package com.vkpdeveloper.ftw.ai

import android.content.Context
import android.content.SharedPreferences
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.ai.text.SelectedTextActivity
import com.vkpdeveloper.ftw.assistant.PhoneAssistant
import com.vkpdeveloper.ftw.data.Prefs
import java.io.File

/**
 * Keeps ftw's entries in other apps' menus, and ftw as an assistant choice,
 * in step with the AI level: "Ask" and "Rewrite" need On, the assistant
 * needs AI not Off.
 */
object AiSurfaces {
    // Held strongly: SharedPreferences only keeps a weak reference to listeners.
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /** Follows the AI level from now on. Cheap, so it runs on the main thread at launch. */
    fun start(context: Context) {
        if (listener != null) return
        val app = context.applicationContext
        // The level falls back to the chat switch until it is first set, so both keys matter.
        val file = app.getSharedPreferences("com.vkpdeveloper.ftw", Context.MODE_PRIVATE)
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == Prefs.AI_MODE || key == "CHAT_GPT_ENABLED") sync(app)
        }.also(file::registerOnSharedPreferenceChangeListener)
    }

    /**
     * At every start, off the main thread. The menu entries sync once per app
     * version: they only move when the level changes, which [start]'s listener
     * covers, or when an update ships different manifest defaults. The marker
     * sits outside every backup, so a restored install still syncs once.
     */
    fun syncIfUpdated(context: Context) {
        val app = context.applicationContext
        // Every time: Android ends the app as another assistant is picked, so only the next start can
        // tell. It also keeps the phone's own recognizer known for when FTW becomes the assistant.
        PhoneAssistant.sync(app)
        val marker = File(app.noBackupFilesDir, MARKER)
        val version = BuildConfig.VERSION_CODE.toString()
        if (runCatching { marker.readText() }.getOrNull() == version) return
        SelectedTextActivity.sync(app)
        runCatching { marker.writeText(version) }
    }

    private fun sync(context: Context) {
        SelectedTextActivity.sync(context)
        PhoneAssistant.sync(context)
    }

    private const val MARKER = "ai_surfaces_synced"
}

package com.vkpdeveloper.ftw.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * The AI settings, stored in the same SharedPreferences file as
 * [com.vkpdeveloper.ftw.data.Prefs] (so AppConfigStore mirrors them to the
 * `ai` section of config.json) but kept in their own class so the shared
 * Prefs file doesn't grow an AI block every agent edits.
 *
 * Read through [AiGate] for decisions; this class only stores values.
 */
class AiSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("com.vkpdeveloper.ftw", 0)

    var mode: AiMode
        // Before the switch existed, "AI on" was the Chat switch.
        get() = AiMode.from(prefs.getString(MODE, null))
            ?: if (prefs.getBoolean("CHAT_GPT_ENABLED", false)) AiMode.ON else AiMode.OFF
        set(value) = prefs.edit { putString(MODE, value.id) }

    var scopes: Set<AiScope>
        get() = prefs.getString(SCOPES, null)
            ?.split(',')?.mapNotNull { AiScope.from(it.trim()) }?.toSet()
            ?: AiScope.defaults
        set(value) = prefs.edit { putString(SCOPES, value.map { it.id }.sorted().joinToString(",")) }

    var hideNumbers: Boolean
        get() = prefs.getBoolean(HIDE_NUMBERS, true)
        set(value) = prefs.edit { putBoolean(HIDE_NUMBERS, value) }

    /** Asks per day across every surface but Chats; 0 = no limit. */
    var dailyLimit: Int
        get() = prefs.getInt(DAILY_LIMIT, 0).coerceAtLeast(0)
        set(value) = prefs.edit { putInt(DAILY_LIMIT, value.coerceIn(0, 10_000)) }

    var quickRoute: AiRoute?
        get() = AiRoute.decode(prefs.getString(QUICK_ROUTE, null))
        set(value) = prefs.edit { putString(QUICK_ROUTE, value?.encode().orEmpty()) }

    var thinkingRoute: AiRoute?
        get() = AiRoute.decode(prefs.getString(THINKING_ROUTE, null))
        set(value) = prefs.edit { putString(THINKING_ROUTE, value?.encode().orEmpty()) }

    var onDeviceUse: Set<String>
        get() = prefs.getString(ON_DEVICE_USE, null)?.split(',')?.filter { it in AiConfig.ON_DEVICE_USES }?.toSet()
            ?: setOf("quick")
        set(value) = prefs.edit { putString(ON_DEVICE_USE, value.sorted().joinToString(",")) }

    var activityDays: Int
        get() = prefs.getInt(ACTIVITY_DAYS, 7).coerceIn(1, 90)
        set(value) = prefs.edit { putInt(ACTIVITY_DAYS, value.coerceIn(1, 90)) }

    var customUrl: String
        get() = prefs.getString(CUSTOM_URL, null).orEmpty()
        set(value) = prefs.edit { putString(CUSTOM_URL, value.trim()) }

    fun snapshot() = AiConfig(
        mode = mode,
        scopes = scopes,
        hideNumbers = hideNumbers,
        dailyLimit = dailyLimit,
        quick = quickRoute,
        thinking = thinkingRoute,
        onDeviceUse = onDeviceUse,
        activityDays = activityDays,
        customUrl = customUrl,
    )

    fun apply(config: AiConfig) {
        mode = config.mode
        scopes = config.scopes
        hideNumbers = config.hideNumbers
        dailyLimit = config.dailyLimit
        quickRoute = config.quick
        thinkingRoute = config.thinking
        onDeviceUse = config.onDeviceUse
        activityDays = config.activityDays
        customUrl = config.customUrl
    }

    companion object {
        private const val MODE = "AI_MODE"
        private const val SCOPES = "AI_SCOPES"
        private const val HIDE_NUMBERS = "AI_HIDE_NUMBERS"
        private const val DAILY_LIMIT = "AI_DAILY_LIMIT"
        private const val QUICK_ROUTE = "AI_QUICK_ROUTE"
        private const val THINKING_ROUTE = "AI_THINKING_ROUTE"
        private const val ON_DEVICE_USE = "AI_ON_DEVICE_USE"
        private const val ACTIVITY_DAYS = "AI_ACTIVITY_DAYS"
        private const val CUSTOM_URL = "AI_CUSTOM_URL"

        /** Keys AppConfigStore mirrors to config.json. */
        val KEYS = setOf(MODE, SCOPES, HIDE_NUMBERS, DAILY_LIMIT, QUICK_ROUTE, THINKING_ROUTE, ON_DEVICE_USE, ACTIVITY_DAYS, CUSTOM_URL)
    }
}

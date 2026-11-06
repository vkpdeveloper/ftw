package com.vkpdeveloper.ftw.ai.voice

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * The `voice` section of config.json: the languages people speak (N60, A23)
 * and whether FTW answers before the phone is unlocked (N57, A30).
 */
data class VoiceConfig(
    /** BCP 47 tags, first is the main one; empty means the phone's language. */
    val speakIn: List<String> = emptyList(),
    /** A tag to always reply in; empty means the language they spoke. */
    val replyIn: String = "",
    /** Off: on the lock screen FTW only says to unlock, nothing personal. */
    val answerOnLockScreen: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("speakIn", JSONArray(speakIn))
        .put("replyIn", replyIn)
        .put("answerOnLockScreen", answerOnLockScreen)

    companion object {
        /** The languages offered in Settings: what FTW's users mix most, plus the phone's own. */
        val CHOICES = listOf("en-IN", "en-US", "en-GB", "hi-IN", "ta-IN", "te-IN", "kn-IN", "ml-IN", "mr-IN", "bn-IN", "gu-IN", "pa-IN", "ur-IN", "es-ES", "fr-FR", "de-DE", "ar-SA")
        const val MAX_SPOKEN = 4

        fun fromJson(json: JSONObject?): VoiceConfig {
            if (json == null) return VoiceConfig()
            val spoken = json.optJSONArray("speakIn")?.let { a -> List(a.length()) { a.optString(it).trim() } }.orEmpty()
                .filter(::isTag).distinct().take(MAX_SPOKEN)
            return VoiceConfig(
                speakIn = spoken,
                replyIn = json.optString("replyIn").trim().takeIf(::isTag).orEmpty(),
                answerOnLockScreen = json.optBoolean("answerOnLockScreen", false),
            )
        }

        private fun isTag(tag: String) = tag.length in 2..20 && Locale.forLanguageTag(tag).language.isNotEmpty()

        /** "Hindi (India)" in the phone's own language. */
        fun label(tag: String): String = Locale.forLanguageTag(tag).let { it.getDisplayName(Locale.getDefault()) }
    }
}

/** Stores [VoiceConfig] in one Prefs key so AppConfigStore mirrors it to config.json. */
class VoiceSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("com.vkpdeveloper.ftw", 0)

    var config: VoiceConfig
        get() = runCatching { VoiceConfig.fromJson(prefs.getString(KEY, null)?.let(::JSONObject)) }
            .getOrDefault(VoiceConfig())
        set(value) = prefs.edit { putString(KEY, value.toJson().toString()) }

    fun update(change: (VoiceConfig) -> VoiceConfig) {
        config = change(config)
    }

    companion object {
        const val KEY = "AI_VOICE"
        val KEYS = setOf(KEY)
    }
}

package com.vkpdeveloper.ftw.ai.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.RecognizerIntent
import java.util.Locale

/**
 * The languages from Settings > AI > Languages (N60, A23), applied to speech
 * and to every AI reply.
 */
object VoiceLanguages {
    /** The language speech listens for first: the first one picked, else the phone's. */
    fun main(context: Context): String =
        VoiceSettings(context).config.speakIn.firstOrNull() ?: Locale.getDefault().toLanguageTag()

    /** The language replies are read aloud in: the reply language, else the main one. */
    fun reply(context: Context): String = VoiceSettings(context).config.replyIn.ifEmpty { main(context) }

    /** Speech that may switch between the picked languages (Android 14+ can tell them apart). */
    fun addTo(request: Intent, context: Context): Intent {
        val spoken = VoiceSettings(context).config.speakIn
        request.putExtra(RecognizerIntent.EXTRA_LANGUAGE, spoken.firstOrNull() ?: Locale.getDefault().toLanguageTag())
        if (spoken.size > 1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            request.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
            request.putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, ArrayList(spoken))
            request.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
            request.putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, ArrayList(spoken))
        }
        return request
    }

    /** [instructions] plus the reply-language line, when the person set one. */
    fun withReply(context: Context, instructions: String): String =
        replyLine(VoiceSettings(context).config)?.let { "$instructions\n\n$it" } ?: instructions

    internal fun replyLine(config: VoiceConfig): String? {
        val names = config.speakIn.map(::english)
        return when {
            config.replyIn.isNotEmpty() -> "Always reply in ${english(config.replyIn)}."
            names.size > 1 -> "They speak ${names.joinToString(" and ")}, often mixed. Reply in the language of their last message, mixing the way they do."
            names.size == 1 && !names[0].equals("English", ignoreCase = true) ->
                "They usually speak ${names[0]}. Reply in the language of their last message."
            else -> null
        }
    }

    private fun english(tag: String) = Locale.forLanguageTag(tag).getDisplayLanguage(Locale.ENGLISH).ifBlank { tag }
}

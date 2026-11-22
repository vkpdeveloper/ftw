package com.vkpdeveloper.ftw.assistant

import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import androidx.core.content.edit

/**
 * Whether the phone's language pack is installed for on-device speech. The
 * answer almost never changes, so it is checked at most once a day instead of
 * on every mic start. A wrong cached "yes" is caught by the recognizer's own
 * error, which falls back to the default service.
 */
internal object OnDeviceSpeech {
    private const val KEY = "ASSISTANT_ON_DEVICE_SPEECH"
    private const val DAY_MS = 24 * 60 * 60_000L

    fun language(): String = java.util.Locale.getDefault().toLanguageTag()

    /**
     * Errors from the on-device recognizer that mean "this phone can't do it
     * here"; listening again with the default service usually works.
     */
    val fallbackErrors = setOf(
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
        SpeechRecognizer.ERROR_CLIENT,
        SpeechRecognizer.ERROR_SERVER,
        SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT,
    )

    /** Whether to try on-device speech first, given what [cached] knows about the language pack. */
    fun preferred(context: Context, installed: Boolean?): Boolean =
        installed != false &&
            Build.VERSION.SDK_INT >= 33 &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    /** The on-device recognizer when [onDevice], otherwise the phone's own speech service. */
    fun recognizer(context: Context, onDevice: Boolean): SpeechRecognizer =
        if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else PhoneRecognizer.component(context)
            // Straight to the phone's recognizer, not through FTW's forwarding one.
            ?.let { SpeechRecognizer.createSpeechRecognizer(context, it) }
            ?: SpeechRecognizer.createSpeechRecognizer(context)

    /** True or false when checked for [language] in the last day, null when unknown. */
    fun cached(context: Context, language: String = language(), now: Long = System.currentTimeMillis()): Boolean? {
        val stored = prefs(context).getString(KEY, null)?.split('|') ?: return null
        if (stored.size != 3 || stored[0] != language) return null
        val at = stored[1].toLongOrNull() ?: return null
        if (now - at !in 0 until DAY_MS) return null
        return stored[2] == "1"
    }

    fun remember(context: Context, language: String, installed: Boolean) {
        prefs(context).edit {
            putString(KEY, "$language|${System.currentTimeMillis()}|${if (installed) 1 else 0}")
        }
    }

    /** Called when a finger lands on the edge tab, so the capsule finds the answer ready. */
    fun warm(context: Context) {
        if (Build.VERSION.SDK_INT < 33 || cached(context) != null) return
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            remember(context, language(), false)
            return
        }
        check(context, language()) {}
    }

    @RequiresApi(33)
    fun check(context: Context, language: String, onResult: (Boolean) -> Unit) {
        val recognizer = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()
            ?: return onResult(false)
        val request =
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        fun done(installed: Boolean) {
            recognizer.destroy()
            remember(context, language, installed)
            onResult(installed)
        }
        runCatching {
            recognizer.checkRecognitionSupport(
                request,
                context.mainExecutor,
                object : RecognitionSupportCallback {
                    override fun onSupportResult(support: RecognitionSupport) =
                        done(support.installedOnDeviceLanguages.any { it.equals(language, ignoreCase = true) })

                    override fun onError(error: Int) = done(false)
                },
            )
        }.onFailure { done(false) }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences("com.vkpdeveloper.ftw", Context.MODE_PRIVATE)
}

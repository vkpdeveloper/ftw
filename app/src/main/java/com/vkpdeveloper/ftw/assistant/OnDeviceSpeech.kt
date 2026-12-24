package com.vkpdeveloper.ftw.assistant

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import java.util.Locale

/**
 * Whether the phone's language pack is installed for on-device speech. The
 * answer almost never changes, so the last one is used however old it is and
 * the microphone never waits for it. A wrong "yes" is caught by the
 * recognizer's own error, which falls back to the default service; a "no" is
 * looked at again after a day ([refresh]).
 */
internal object OnDeviceSpeech {
    private const val KEY = "ASSISTANT_ON_DEVICE_SPEECH"
    private const val DAY_MS = 24 * 60 * 60_000L
    private const val CHECK_LIMIT_MS = 5_000L

    /** Checks under way by language, with everyone waiting for the answer. Main thread only. */
    private val asking = mutableMapOf<String, MutableList<(Boolean) -> Unit>>()

    /**
     * Without the extras Android 14 adds for regional preferences, such as
     * "en-IN-u-mu-celsius": recognizers don't know a language by that name.
     */
    fun language(): String =
        Locale.Builder().setLocale(Locale.getDefault()).clearExtensions().build().toLanguageTag()

    /** Whether anything on this phone can turn speech into text; CalmOS's own forwarding service can't. */
    fun canListen(context: Context): Boolean =
        PhoneRecognizer.component(context) != null ||
            Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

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

    /** The ones that say the language pack isn't there. The rest can pass. */
    val missingLanguage = setOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)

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

    /**
     * Whether to listen on the phone itself. [answer] comes at once when it is
     * known, otherwise after a check that can take seconds, so don't wait long.
     */
    fun choose(context: Context, language: String, answer: (Boolean) -> Unit) {
        val installed = cached(context, language)
        when {
            !preferred(context, installed) -> answer(false)
            installed == null && Build.VERSION.SDK_INT >= 33 -> check(context, language, answer)
            else -> answer(true)
        }
    }

    /** What the last check for [language] found, null when it was never checked. */
    fun cached(context: Context, language: String = language()): Boolean? = lastCheck(context, language)?.first

    /** The last answer for [language] and when it was found. */
    private fun lastCheck(context: Context, language: String): Pair<Boolean, Long>? {
        val stored = prefs(context).getString(KEY, null)?.split('|') ?: return null
        if (stored.size != 3 || stored[0] != language) return null
        val at = stored[1].toLongOrNull() ?: return null
        return (stored[2] == "1") to at
    }

    fun remember(context: Context, language: String, installed: Boolean) {
        prefs(context).edit {
            putString(KEY, "$language|${System.currentTimeMillis()}|${if (installed) 1 else 0}")
        }
    }

    /** The last on-device listen failed. Main thread only. */
    private var failedBefore = false

    /**
     * On-device speech didn't work. Once can be a hiccup, and the other service
     * may need internet, so unless it is [sure] only a second time in a row counts.
     */
    fun failed(context: Context, language: String, sure: Boolean) {
        if (sure || failedBefore) remember(context, language, installed = false)
        failedBefore = !sure && !failedBefore
    }

    fun worked() {
        failedBefore = false
    }

    /**
     * Looks again for a language pack installed since the last "no", once a
     * day. Call it when nothing is listening: a check shares the recognizer's
     * connection and can break off a listen that is just starting.
     */
    fun refresh(context: Context, now: Long = System.currentTimeMillis()) {
        val language = language()
        val (installed, at) = lastCheck(context, language) ?: return
        if (installed || now - at in 0 until DAY_MS) return
        if (Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
            check(context, language) {}
    }

    /** Called as the assistant opens, so the first listen finds the answer ready. */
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
        asking[language]?.let {
            it += onResult
            return
        }
        val recognizer = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()
            ?: return onResult(false)
        val waiting = mutableListOf(onResult)
        asking[language] = waiting
        val limit = Handler(Looper.getMainLooper())
        val request =
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        /** [installed] is null when the check itself failed, which says nothing about the pack. */
        fun done(installed: Boolean?) {
            if (asking[language] !== waiting) return
            asking -= language
            limit.removeCallbacksAndMessages(null)
            recognizer.destroy()
            if (installed != null) remember(context, language, installed)
            waiting.forEach { it(installed == true) }
        }
        // The service can go away without ever answering.
        limit.postDelayed({ done(null) }, CHECK_LIMIT_MS)
        runCatching {
            recognizer.checkRecognitionSupport(
                request,
                context.mainExecutor,
                object : RecognitionSupportCallback {
                    override fun onSupportResult(support: RecognitionSupport) =
                        done(support.installedOnDeviceLanguages.any { it.equals(language, ignoreCase = true) })

                    override fun onError(error: Int) =
                        done(if (error == SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT) false else null)
                },
            )
        }.onFailure { done(null) }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences("com.vkpdeveloper.ftw", Context.MODE_PRIVATE)
}

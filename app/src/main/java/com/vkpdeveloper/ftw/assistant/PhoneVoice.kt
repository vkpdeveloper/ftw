package com.vkpdeveloper.ftw.assistant

import android.content.Context
import android.icu.lang.UScript
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import androidx.annotation.RequiresApi
import com.vkpdeveloper.ftw.ai.WebSearch
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.markdownPlainText
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The phone's own text to speech. Making one starts the engine, which can take
 * a second, so it is made as the bar opens. Main thread only.
 *
 * The microphone may open the moment [speak] is done, so every way out of it
 * stops the engine first, and no engine trouble can keep it from ending.
 *
 * @param onTakenOver something else needs the speaker, like a ringing phone:
 * the whole turn should stop, not go on to listen.
 * @param phoneOnly nothing may leave the phone, so neither may the words for a
 * voice that is made on a server.
 */
// Temporary: makes CI build and test as if the app changed.
internal class PhoneVoice(
    context: Context,
    private val onTakenOver: () -> Unit = {},
    private val phoneOnly: () -> Boolean = { false },
) : AssistantVoice {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val focus = TransientFocus(app, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) {
        if (speaking?.isActive == true) onTakenOver()
    }
    private val started = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(app) { status -> started.complete(status == TextToSpeech.SUCCESS) }
    private var speaking: Job? = null
    @Volatile private var utterance: Utterance? = null
    private var count = 0
    /** The engine is on another voice than the user picked for it. */
    private var switched = false

    private class Utterance(val id: String) {
        val begun = CompletableDeferred<Unit>()
        /** Sound came out. */
        @Volatile var spoken = false
        val over = CompletableDeferred<Unit>()
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(id: String) = on(id) {
            it.spoken = true
            it.begun.complete(Unit)
        }

        override fun onDone(id: String) = end(id)

        @Deprecated("Still what engines call before API 21's version with a code.")
        override fun onError(id: String) = fail(id)

        override fun onError(id: String, code: Int) = fail(id)

        override fun onStop(id: String, interrupted: Boolean) = end(id)

        private fun fail(id: String) {
            on(id) { it.spoken = false }
            end(id)
        }

        private fun end(id: String) = on(id) {
            it.begun.complete(Unit)
            it.over.complete(Unit)
        }

        private fun on(id: String, act: (Utterance) -> Unit) {
            utterance?.takeIf { it.id == id }?.let(act)
        }
    }

    init {
        engine.setOnUtteranceProgressListener(progress)
        engine.setAudioAttributes(SPEECH)
    }

    override fun speak(text: String, onDone: (spoken: Boolean) -> Unit) {
        stop()
        val words = plainWords(text)
        // Lazy, so [speaking] is set before words that can't be spoken end at once.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val spoken = words.isNotEmpty() && say(words)
            speaking = null
            onDone(spoken)
        }
        speaking = job
        job.start()
    }

    override fun stop() {
        val job = speaking ?: return
        speaking = null
        job.cancel()
        hush()
    }

    fun release() {
        stop()
        scope.cancel()
        runCatching { engine.shutdown() }
    }

    /** False when nobody can have heard it. */
    private suspend fun say(words: String): Boolean {
        // With the volume down the microphone would only open late.
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return false
        if (withTimeoutOrNull(START_MS) { started.await() } != true) return false
        if (!pickVoice(words) || !focus.take()) return false
        val turn = Utterance("assistant-${count++}")
        utterance = turn
        val accepted = engine.speak(words, TextToSpeech.QUEUE_FLUSH, Bundle(), turn.id) == TextToSpeech.SUCCESS
        if (accepted) awaitEnd(turn, words)
        hush()
        // The last word is still leaving the speaker. Heard by the microphone it could pass for an answer.
        if (accepted) delay(if (overBluetooth()) BLUETOOTH_TAIL_MS else TAIL_MS)
        return turn.spoken
    }

    /** Until the words are over, or it is clear the engine will never say so. */
    private suspend fun awaitEnd(turn: Utterance, words: String) {
        withTimeoutOrNull(START_MS) { turn.begun.await() } ?: return
        withTimeoutOrNull(5_000L + words.length * SLOWEST_LETTER_MS) {
            while (!turn.over.isCompleted) {
                if (withTimeoutOrNull(CHECK_MS) { turn.over.await() } == null && !engine.isSpeaking) return@withTimeoutOrNull
            }
        }
    }

    /** Headphones, a speaker or a car, where sound arrives late. */
    private fun overBluetooth(): Boolean =
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
        }

    private fun hush() {
        utterance = null
        runCatching { engine.stop() }
        focus.give()
    }

    /** False when these words can't be read out: an English voice only makes noise of Hindi. */
    private suspend fun pickVoice(words: String): Boolean {
        if (switched) engine.defaultVoice?.let { engine.voice = it }
        switched = false
        val script = foreignScript(words)
        val language = when {
            script != null -> reader(script)
            Build.VERSION.SDK_INT >= 29 -> detect(words)
            else -> null
        }
        // The phone's own language keeps the voice the user picked for it.
        if (language != null && language.language != Locale.getDefault().language) {
            if (engine.isLanguageAvailable(language) >= TextToSpeech.LANG_AVAILABLE) {
                engine.language = language
                switched = true
            } else if (script != null) return false
        }
        return !phoneOnly() || keepOnPhone()
    }

    /** Swaps a voice that sends the words to a server for one that is on the phone. False when there is none. */
    private fun keepOnPhone(): Boolean {
        val voice = engine.voice ?: return false
        if (!voice.isNetworkConnectionRequired) return true
        val here = engine.voices.orEmpty().filter {
            it.locale.language == voice.locale.language && !it.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
        }
        val local = here.find { it.locale == voice.locale } ?: here.firstOrNull() ?: return false
        // Refused, it would still be the one that needs a server.
        if (engine.setVoice(local) != TextToSpeech.SUCCESS) return false
        switched = true
        return true
    }

    /** The language of Latin words, or null when they are too few or unclear to tell. */
    @RequiresApi(29)
    private suspend fun detect(words: String): Locale? {
        if (words.length < 20) return null
        val guess = scope.async(Dispatchers.Default) {
            runCatching {
                val found = app.getSystemService(TextClassificationManager::class.java).textClassifier
                    .detectLanguage(TextLanguage.Request.Builder(words).build())
                if (found.localeHypothesisCount == 0) return@runCatching null
                found.getLocale(0).takeIf { found.getConfidenceScore(it) >= 0.7f }?.toLocale()
            }.getOrNull()
        }
        // The phone's classifier can take seconds the first time, and can't be interrupted.
        return withTimeoutOrNull(DETECT_MS) { guess.await() }
    }

    internal companion object {
        /** An engine that hasn't started by now is given up on. */
        const val START_MS = 3_000L
        const val TAIL_MS = 150L
        const val BLUETOOTH_TAIL_MS = 400L
        private const val CHECK_MS = 1_000L
        private const val DETECT_MS = 400L
        /** Slow speech in a language of whole syllables per letter. */
        private const val SLOWEST_LETTER_MS = 250L

        /** A language for each script, the best known one that is written in it. */
        private val READERS = mapOf(
            UScript.DEVANAGARI to "hi",
            UScript.BENGALI to "bn",
            UScript.GURMUKHI to "pa",
            UScript.GUJARATI to "gu",
            UScript.TAMIL to "ta",
            UScript.TELUGU to "te",
            UScript.KANNADA to "kn",
            UScript.MALAYALAM to "ml",
            UScript.ARABIC to "ar",
            UScript.HEBREW to "he",
            UScript.CYRILLIC to "ru",
            UScript.GREEK to "el",
            UScript.THAI to "th",
            UScript.HANGUL to "ko",
            UScript.HIRAGANA to "ja",
            UScript.KATAKANA to "ja",
            UScript.HAN to "zh",
        )

        /** The script most of the letters are in; null for Latin and the rest. */
        fun foreignScript(text: String): Int? {
            val scripts = text.filter(Char::isLetter).groupingBy { UScript.getScript(it.code) }.eachCount()
            // Japanese mixes in Chinese characters, never the other way round.
            return scripts.keys.find { READERS[it] == "ja" }
                ?: scripts.maxByOrNull { it.value }?.key?.takeIf(READERS::containsKey)
        }

        /**
         * Whose voice reads [script]. A language of the user's own that is
         * written in it goes first: many share one, and a Russian voice
         * mangles Ukrainian.
         */
        fun reader(script: Int): Locale {
            val own = LocaleList.getDefault()
            return (0 until own.size()).map(own::get).find { script in (UScript.getCode(it) ?: intArrayOf()) }
                ?: Locale.forLanguageTag(READERS.getValue(script))
        }

        /** How [markdownPlainText] writes a link: the words in quotes, then the address. */
        private val LINK = Regex("\"([^\"]*)\"\\s*\\(https?://[^\\s)]*\\)")
        private val URL = Regex("""https?://\S+""")
        // Emoji are read out by name. A degree sign is the one symbol worth saying.
        private val SYMBOLS = Regex("""(?!°)\p{So}[\uFE0F\u200D\p{Sk}]*""")
        private val LIST_MARK = Regex("""^(?:[-*•]|\d{1,2}[.)])\s+""")
        /** Longer than this, nobody listens to the end. */
        private const val MAX_SPOKEN = 400

        /** What a person would say of [markdown]: no marks, web addresses or emoji, and only the start of a long one. */
        fun plainWords(markdown: String): String {
            // Left in, these come back as quotes and slashes.
            val words = markdownPlainText(markdown.replace(Regex("~~|`"), ""))
                .replace(LINK, "$1")
                .replace(URL) { WebSearch.domain(it.value) }
                .replace(SYMBOLS, "")
                .lines()
                .map { it.trim().replace(LIST_MARK, "") }
                .filter { it.isNotEmpty() }
                // A line break is a pause.
                .joinToString(" ") { if (it.last() in ".!?:;,…।。？！") it else "$it." }
                .replace(Regex("\\s+"), " ")
                .replace(Regex("\\s([?!.,])"), "$1")
            if (words.length <= MAX_SPOKEN) return words
            val end = Regex("[.!?](?= )|[।。？！]").findAll(words.take(MAX_SPOKEN)).lastOrNull()?.range?.last
                // Thai, for one, writes no spaces between words.
                ?: words.lastIndexOf(' ', MAX_SPOKEN).takeIf { it > 0 } ?: (MAX_SPOKEN - 1)
            return words.take(end + 1).trim() + " The rest is on the screen."
        }
    }
}

private val SPEECH: AudioAttributes = AudioAttributes.Builder()
    .setUsage(if (Build.VERSION.SDK_INT >= 26) AudioAttributes.USAGE_ASSISTANT else AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()

/**
 * Has other apps pause their sound for a moment. They carry on after [give].
 *
 * @param gain how much is asked for, one of [AudioManager]'s AUDIOFOCUS_GAIN values.
 * @param onLost another app or a phone call took the sound.
 */
internal class TransientFocus(context: Context, private val gain: Int, private val onLost: () -> Unit = {}) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var held = false
    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS) held = false
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) onLost()
    }
    private val request =
        if (Build.VERSION.SDK_INT >= 26)
            AudioFocusRequest.Builder(gain)
                .setAudioAttributes(SPEECH)
                .setOnAudioFocusChangeListener(listener)
                .build()
        else null

    /** False when something louder, like a phone call, won't give it. */
    @Suppress("DEPRECATION")
    fun take(): Boolean {
        if (held) return true
        val answer =
            if (Build.VERSION.SDK_INT >= 26 && request != null) audio.requestAudioFocus(request)
            else audio.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, gain)
        held = answer == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return held
    }

    @Suppress("DEPRECATION")
    fun give() {
        if (!held) return
        held = false
        if (Build.VERSION.SDK_INT >= 26 && request != null) audio.abandonAudioFocusRequest(request)
        else audio.abandonAudioFocus(listener)
    }
}

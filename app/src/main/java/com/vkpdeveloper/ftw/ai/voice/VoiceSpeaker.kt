package com.vkpdeveloper.ftw.ai.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Says text out loud in the reply language from Settings > AI > Languages,
 * for reading a screen aloud (N23). [say]'s callback runs on the main thread once
 * the reply has been spoken, failed, or couldn't start; never after [stop].
 */
class VoiceSpeaker(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var ready = false
    private var waiting: String? = null
    private var turn = 0
    private var onDone: (() -> Unit)? = null

    fun say(text: String, done: () -> Unit) {
        turn++
        onDone = done
        val spoken = plain(text)
        val tts = engine
        when {
            spoken.isBlank() -> finished(turn.toString())
            tts == null -> {
                waiting = spoken
                engine = TextToSpeech(app) { status -> main.post { started(status) } }
            }
            !ready -> waiting = spoken
            else -> speak(tts, spoken)
        }
    }

    fun stop() {
        turn++
        onDone = null
        waiting = null
        engine?.stop()
    }

    fun shutdown() {
        stop()
        engine?.shutdown()
        engine = null
        ready = false
    }

    private fun started(status: Int) {
        val tts = engine ?: return
        if (status != TextToSpeech.SUCCESS) {
            engine = null
            finished(turn.toString())
            return
        }
        ready = true
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                main.post { finished(utteranceId) }
            }

            @Deprecated("Still called on older engines.")
            override fun onError(utteranceId: String?) {
                main.post { finished(utteranceId) }
            }
        })
        waiting?.let { speak(tts, it) }
        waiting = null
    }

    private fun speak(tts: TextToSpeech, text: String) {
        runCatching { tts.language = Locale.forLanguageTag(VoiceLanguages.reply(app)) }
        val result = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, turn.toString())
        if (result != TextToSpeech.SUCCESS) finished(turn.toString())
    }

    private fun finished(utteranceId: String?) {
        if (utteranceId != turn.toString()) return
        val done = onDone ?: return
        onDone = null
        done()
    }

    companion object {
        /** Markdown marks read aloud as "asterisk", so they go. */
        internal fun plain(text: String) =
            text.replace(Regex("[*_`#>]+"), "").replace(Regex("\\[([^]]*)]\\([^)]*\\)"), "$1").trim()
    }
}

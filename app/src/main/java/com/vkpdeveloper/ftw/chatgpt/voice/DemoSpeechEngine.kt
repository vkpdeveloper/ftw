package com.vkpdeveloper.ftw.chatgpt.voice

import android.content.Context
import com.vkpdeveloper.ftw.BuildConfig
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Debug builds only: a scripted recognizer so voice input can be tried on an
 * emulator that can't hear anyone. Each stretch "speaks" one sentence with
 * speech-like loudness, then pauses the way a real recognizer ends a stretch.
 * Turned on by an empty `files/voice_demo` file:
 * `adb shell run-as com.vkpdeveloper.ftw.debug touch files/voice_demo`.
 */
internal class DemoSpeechEngine(private val scope: CoroutineScope) : SpeechEngine {
    private var job: Job? = null
    private var stretch = 0
    private var said = ""
    private var events: SpeechEvents? = null

    override fun listen(events: SpeechEvents) {
        job?.cancel()
        this.events = events
        val sentence = SCRIPT[stretch++ % SCRIPT.size]
        val words = sentence.split(' ')
        job = scope.launch {
            said = ""
            var t = 0
            words.forEachIndexed { index, _ ->
                repeat(STEPS_PER_WORD) {
                    events.onLevel(loudness(t++))
                    delay(STEP_MS)
                }
                said = words.take(index + 1).joinToString(" ")
                events.onPartial(said)
            }
            repeat(PAUSE_STEPS) {
                events.onLevel(-2f)
                delay(STEP_MS)
            }
            events.onWords(sentence)
        }
    }

    override fun stop() {
        val events = events ?: return
        job?.cancel()
        job = scope.launch {
            delay(STOP_DELAY_MS)
            events.onWords(said)
        }
    }

    override fun destroy() {
        job?.cancel()
        events = null
    }

    companion object {
        fun isOn(context: Context): Boolean =
            BuildConfig.DEBUG && File(context.filesDir, "voice_demo").exists()

        /** Syllable bumps over a slow swell, like a voice, in the recognizer's own scale. */
        fun loudness(step: Int): Float {
            val syllable = abs(sin(step * PI / 3)).toFloat()
            val swell = 0.6f + 0.4f * sin(step * PI / 17).toFloat()
            return -2f + 12f * syllable * swell
        }

        private const val STEP_MS = 50L
        private const val STEPS_PER_WORD = 6
        private const val PAUSE_STEPS = 16
        // Long enough to see the Transcribing state.
        private const val STOP_DELAY_MS = 900L
        private val SCRIPT = listOf(
            "I want to plan a quiet week with less time on my phone.",
            "Mornings should start without any apps until nine.",
            "Can you suggest three small habits and a simple evening routine that helps me sleep earlier?",
            "Also remind me to call my mother on Sunday.",
        )
    }
}

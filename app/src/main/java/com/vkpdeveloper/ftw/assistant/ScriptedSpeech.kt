package com.vkpdeveloper.ftw.assistant

import android.os.Handler
import android.os.Looper
import android.speech.SpeechRecognizer
import com.vkpdeveloper.ftw.chatgpt.voice.DemoSpeechEngine
import java.io.File

/**
 * Debug builds only: a scripted recognizer, so a whole conversation can be
 * tested and recorded on an emulator that can't hear anyone. Each listen
 * "speaks" the next line of [file]; an empty line, or the end of the file,
 * is a user who says nothing. Writing the file again starts it over, and so
 * does opening the assistant again. Everything above the recognizer is real.
 *
 * `adb shell "run-as com.vkpdeveloper.ftw.debug sh -c 'printf \"okay call mom\nyes\n\" > files/assistant_voice_demo'"`
 */
internal class ScriptedSpeech(private val file: File) : SpeechSource {
    val isOn get() = file.exists()

    private val main = Handler(Looper.getMainLooper())
    private var writtenAt = 0L
    private var next = 0
    private var report: SpeechSource.Report? = null
    private var said = ""

    override fun chooseOnDevice(answer: (Boolean) -> Unit) = answer(false)

    override fun start(onDevice: Boolean, report: SpeechSource.Report) {
        destroy()
        this.report = report
        if (file.lastModified() != writtenAt) {
            writtenAt = file.lastModified()
            next = 0
        }
        val line = file.readLines().getOrNull(next++)?.trim().orEmpty()
        var at = OPEN_MS
        main.postDelayed({ report.onOpen() }, at)
        if (line.isEmpty()) {
            main.postDelayed({ report.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }, at + SILENCE_MS)
            return
        }
        at += THINK_MS
        main.postDelayed({ report.onSpeech() }, at)
        val words = line.split(' ')
        var step = 0
        words.indices.forEach { index ->
            repeat(STEPS_PER_WORD) {
                val loudness = DemoSpeechEngine.loudness(step++)
                main.postDelayed({ report.onLevel(loudness) }, at)
                at += STEP_MS
            }
            main.postDelayed(
                {
                    said = words.take(index + 1).joinToString(" ")
                    report.onWords(said)
                },
                at,
            )
        }
        main.postDelayed({ report.onLevel(-2f) }, at + STEP_MS)
        main.postDelayed({ report.onSpeechEnd() }, at + PAUSE_MS)
        main.postDelayed({ report.onResults(listOf(line)) }, at + PAUSE_MS + RESULT_MS)
    }

    override fun stop() {
        val report = report ?: return
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ report.onResults(listOf(said)) }, RESULT_MS)
    }

    override fun destroy() {
        main.removeCallbacksAndMessages(null)
        report = null
        said = ""
    }

    override fun onDeviceFailed(sure: Boolean) = Unit

    private companion object {
        const val OPEN_MS = 150L
        const val THINK_MS = 400L
        const val STEP_MS = 50L
        const val STEPS_PER_WORD = 6
        const val PAUSE_MS = 800L
        const val RESULT_MS = 200L
        // As long as Google's recognizer waits for a first word.
        const val SILENCE_MS = 5_000L
    }
}

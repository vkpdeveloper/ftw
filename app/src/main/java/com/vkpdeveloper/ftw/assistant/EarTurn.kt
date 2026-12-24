package com.vkpdeveloper.ftw.assistant

import android.speech.SpeechRecognizer

/** What an [EarTurn] listens through: the phone's recognizer, or a script in debug builds. */
internal interface SpeechSource {
    /** Whether to listen on the phone itself; may answer at once, late, or never. */
    fun chooseOnDevice(answer: (Boolean) -> Unit)

    /** Opens the microphone with a fresh recognizer, dropping any earlier one. */
    fun start(onDevice: Boolean, report: Report)

    /** Stops the microphone; the words still come through the report. */
    fun stop()

    fun destroy()

    /** On-device speech didn't work this time. [sure] when it can't work here at all. */
    fun onDeviceFailed(sure: Boolean)

    interface Report {
        fun onOpen()
        fun onSpeech()
        fun onLevel(rmsdB: Float)
        /** The words so far. [others] are what they could have been instead, once the recognizer says. */
        fun onWords(text: String, others: List<String> = emptyList())
        fun onSpeechEnd()
        fun onResults(alternatives: List<String>)
        fun onError(error: Int)
    }
}

/** One alarm at a time: a new [wake] replaces the last. */
internal interface EarClock {
    fun now(): Long

    /** Runs [then] after [ms], never from inside this call. */
    fun wake(ms: Long, then: () -> Unit)

    fun sleep()
}

/**
 * One listen, from opening the microphone to its single ending. Decides when
 * the user is done, what to do when the recognizer fails, and which words
 * count. Knows nothing of Android beyond its error numbers, so every ending
 * can be tested.
 *
 * Timers are always set before an event goes out, because the receiver may
 * cancel or listen again from inside it.
 */
internal class EarTurn(
    private val source: SpeechSource,
    private val clock: EarClock,
    private val shortAnswer: Boolean,
    private val events: AssistantEar.Events,
    /** The recognizer is gone and the ending is about to be reported. */
    private val onOver: () -> Unit = {},
) {
    private enum class Phase { OPENING, HEARING, ENDING, OVER }

    private var phase = Phase.OPENING
    private var attempt: Attempt? = null
    /** Null until it is decided which recognizer to use. */
    private var onDevice: Boolean? = null
    private var retried = false
    private var readyTold = false
    private var openedAt = 0L
    private var endedAt = 0L
    /** When the listen ends unless more is said. */
    private var endsAt = 0L
    /** The recognizer thinks the talking is over. A pause looks the same until speech begins again. */
    private var quiet = false
    /** Something was said, even if no words have come yet. */
    private var spoke = false
    private val words = SpokenWords(shortAnswer)
    /** Google's result is empty when it had to be stopped; its last words come with these. */
    private var others = emptyList<String>()

    fun start() {
        clock.wake(CHOICE_WAIT_MS) { begin(false) }
        source.chooseOnDevice { if (phase == Phase.OPENING && onDevice == null) begin(it) }
    }

    fun finish() {
        when (phase) {
            // The microphone wasn't open yet, so there is nothing to work out.
            Phase.OPENING -> settle()
            Phase.HEARING -> end(tapped = true)
            Phase.ENDING, Phase.OVER -> Unit
        }
    }

    fun cancel() {
        if (phase != Phase.OVER) close()
    }

    private fun begin(onDevice: Boolean) {
        this.onDevice = onDevice
        phase = Phase.OPENING
        quiet = false
        val attempt = Attempt()
        this.attempt = attempt
        clock.wake(if (onDevice) ON_DEVICE_OPEN_MS else OPEN_MS) { failed(NEVER_OPENED) }
        try {
            source.start(onDevice, attempt)
        } catch (_: RuntimeException) {
            clock.wake(0) { failed(NEVER_OPENED) }
        }
    }

    private fun opened() {
        if (phase != Phase.OPENING) return
        phase = Phase.HEARING
        openedAt = clock.now()
        waitForMore()
        if (readyTold) return
        readyTold = true
        events.onReady()
    }

    /**
     * Recognizers normally notice by themselves that the talking has stopped.
     * Some never do, and most are slow after a plain "yes".
     */
    private fun waitForMore() {
        val wait = when {
            quiet -> QUIET_MS
            words.text.isNotEmpty() ->
                if (shortAnswer && words.count <= SHORT_ANSWER_WORDS) SHORT_ANSWER_PAUSE_MS else PAUSE_MS
            spoke -> UNSEEN_WORDS_MS
            shortAnswer -> NO_ANSWER_MS
            else -> NO_WORDS_MS
        }
        endBy(clock.now() + wait)
    }

    private fun endBy(time: Long) {
        endsAt = minOf(time, openedAt + LONGEST_MS)
        clock.wake((endsAt - clock.now()).coerceAtLeast(0)) { end() }
    }

    /** Talking is over: wait for the last words, but not for long. */
    private fun end(tapped: Boolean = false) {
        phase = Phase.ENDING
        endedAt = clock.now()
        waitForResults()
        source.stop()
        // Not when nobody spoke, so silence after onEnd means words that couldn't be made out.
        if (phase == Phase.ENDING && (spoke || tapped)) events.onEnd()
    }

    /** It didn't have to be stopped: its result or an error came first. */
    private fun endedByItself() {
        if (phase != Phase.HEARING || !quiet) return
        phase = Phase.ENDING
        if (spoke) events.onEnd()
    }

    private fun waitForResults() {
        val wait = when {
            words.text.isNotEmpty() -> if (shortAnswer) ANSWER_RESULT_MS else RESULT_MS
            spoke -> UNSEEN_RESULT_MS
            else -> NOTHING_SAID_MS
        }
        // Late words get a little longer, but can't put the ending off forever.
        val left = endedAt + UNSEEN_RESULT_MS - clock.now()
        clock.wake(minOf(wait, left).coerceAtLeast(0)) { settle() }
    }

    private fun failed(error: Int) {
        endedByItself()
        val nothingMadeOut =
            error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
        when {
            nothingMadeOut && phase != Phase.OPENING -> settle()
            phase == Phase.ENDING && (words.text.isNotEmpty() || !spoke) -> settle()
            // Listening again by itself would only hear the rest of the sentence.
            spoke -> {
                if (onDevice == true) source.onDeviceFailed(sure = error in OnDeviceSpeech.missingLanguage)
                problem(if (error in PASSING || onDevice == true) SAY_AGAIN else message(error))
            }
            !retried && (nothingMadeOut || error in PASSING || onDevice != true && error in NO_CONNECTION) -> {
                retried = true
                phase = Phase.OPENING
                attempt = null
                source.destroy()
                clock.wake(RETRY_PAUSE_MS) { begin(onDevice == true) }
                tellReopening()
            }
            onDevice == true -> {
                source.onDeviceFailed(sure = error in OnDeviceSpeech.missingLanguage)
                // Letting go of one recognizer can break off the next, so that one gets a retry too.
                retried = false
                phase = Phase.OPENING
                tellReopening()
                if (phase == Phase.OPENING) begin(false)
            }
            else -> problem(message(error))
        }
    }

    private fun tellReopening() {
        if (!readyTold) return
        readyTold = false
        events.onReopening()
    }

    /** Ends with the words so far, or as silence when there are none. */
    private fun settle() {
        val guesses = words.guesses(others)
        if (words.text.isEmpty()) over { events.onSilence() }
        else over { events.onHeard(guesses) }
    }

    private fun problem(message: String) = over { events.onProblem(message) }

    private fun over(tell: () -> Unit) {
        if (phase == Phase.OVER) return
        close()
        onOver()
        tell()
    }

    private fun close() {
        phase = Phase.OVER
        attempt = null
        clock.sleep()
        source.destroy()
    }

    /** One recognizer's reports; ignored once it has been replaced or the listen is over. */
    private inner class Attempt : SpeechSource.Report {
        private val live get() = attempt === this

        override fun onOpen() {
            if (live) opened()
        }

        override fun onSpeech() {
            if (!live) return
            spoke = true
            quiet = false
            words.speechBegan()
            // Not every recognizer says it is open first.
            opened()
            if (live && phase == Phase.HEARING) waitForMore()
        }

        override fun onLevel(rmsdB: Float) {
            // Recognizers report roughly -2 (silence) to 10 dB.
            if (live && phase == Phase.HEARING) events.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
        }

        override fun onWords(text: String, others: List<String>) {
            if (!live || text.isBlank()) return
            spoke = true
            opened()
            if (!live) return
            val before = words.text
            words.hear(text)
            this@EarTurn.others = others
            // Repeating the same words is not more talking.
            if (words.text == before) return
            if (phase == Phase.ENDING) waitForResults() else waitForMore()
            events.onPartial(words.text)
        }

        override fun onSpeechEnd() {
            if (!live) return
            opened()
            if (!live || phase != Phase.HEARING) return
            // Google's keep listening and hold the result back until they are told to stop.
            quiet = true
            endBy(minOf(endsAt, clock.now() + QUIET_MS))
        }

        override fun onResults(alternatives: List<String>) {
            if (!live) return
            endedByItself()
            val heard = alternatives.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_ALTERNATIVES)
            if (heard.isEmpty()) return settle()
            val whole = words.finish(heard)
            over { events.onHeard(whole) }
        }

        override fun onError(error: Int) {
            if (live) failed(error)
        }
    }

    companion object {
        /** The language pack check is worth a moment, not the first words. */
        const val CHOICE_WAIT_MS = 400L
        /** It opens within a second when it does. Every moment more is words lost before the other one listens. */
        const val ON_DEVICE_OPEN_MS = 1_500L
        const val OPEN_MS = 5_000L
        const val RETRY_PAUSE_MS = 300L

        const val NO_WORDS_MS = 8_000L
        const val NO_ANSWER_MS = 6_000L
        /** Speech began but the recognizer shows no words until the end. */
        const val UNSEEN_WORDS_MS = 15_000L
        /** Longer than recognizers wait themselves, so it only catches the ones that hang. */
        const val PAUSE_MS = 3_000L
        /**
         * Google's recognizers call the talking over after about 0.8 s without a sound, and take up to 0.4 s to
         * notice that it goes on. With 700 here, "okay call", 1.5 s of thinking and "mom" lost the name in 2 of
         * 10 tries, with 1000 in none.
         */
        const val QUIET_MS = 1_000L
        const val SHORT_ANSWER_PAUSE_MS = 900L
        const val SHORT_ANSWER_WORDS = 2
        /** A television in the room can keep words coming forever. */
        const val LONGEST_MS = 60_000L

        const val RESULT_MS = 1_500L
        const val ANSWER_RESULT_MS = 800L
        const val UNSEEN_RESULT_MS = 5_000L
        const val NOTHING_SAID_MS = 2_000L

        private const val MAX_ALTERNATIVES = 5
        private const val NEVER_OPENED = -1

        /** Usually gone a moment later: the service was still letting go of the last listen. */
        private val PASSING = setOf(
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
            SpeechRecognizer.ERROR_CLIENT,
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
        )

        /**
         * The phone's own service can find its connection gone at one try and have it back at the next.
         * Without a language pack to fall back on, it then says the language is what is missing.
         */
        private val NO_CONNECTION = OnDeviceSpeech.missingLanguage +
            setOf(SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT)

        const val SAY_AGAIN = "Didn't get all of that. Please say it again."

        fun message(error: Int): String = when (error) {
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "No connection for speech. Check your internet or type instead."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "Speech is busy right now. Try again in a moment."
            SpeechRecognizer.ERROR_AUDIO -> "Couldn't use the microphone. Another app may be using it."
            // CalmOS's own access was checked before listening, so it is the speech service that lacks it.
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                "Your phone's speech service isn't allowed to use the microphone. Allow it in Settings."
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                "Speech isn't working in your phone's language right now. Check your internet or type instead."
            NEVER_OPENED -> "The microphone didn't open. Try again or type instead."
            else -> "Speech stopped working. Try again or type instead."
        }
    }
}

/**
 * The words of one listen. After a pause, on-device recognizers can start
 * their text over and never mention the first part again, not even in the
 * final result. So when speech begins anew and the text no longer opens the
 * way it did, the earlier part is kept in front.
 */
internal class SpokenWords(private val shortAnswer: Boolean) {
    private var kept = ""
    private var latest = ""
    private var beganAnew = false

    val text get() = "$kept $latest".trim()
    val count get() = split(text).size

    fun speechBegan() {
        beganAnew = latest.isNotEmpty()
    }

    fun hear(words: String) {
        val new = words.trim()
        if (!shortAnswer && cutsOff(latest, new)) return
        when {
            kept.isNotEmpty() && continues(kept, new) -> kept = ""
            beganAnew && !continues(latest, new) -> kept = text
        }
        beganAnew = false
        latest = new
    }

    /** The final guesses, best first. */
    fun finish(alternatives: List<String>): List<String> {
        hear(alternatives.first())
        return guesses(alternatives)
    }

    /** The words, then [others], each with any earlier part in front. */
    fun guesses(others: List<String>): List<String> =
        (listOf(text) + others.filter { it.isNotBlank() }.map { "$kept ${it.trim()}".trim() }).distinct()

    companion object {
        /** Old Google recognizers put the words they are still unsure of in a separate field. */
        fun withUnsure(sure: String, unsure: String): String {
            val known = sure.trim()
            val maybe = unsure.trim()
            return when {
                maybe.isEmpty() || known.endsWith(maybe) -> known
                maybe.startsWith(known) -> maybe
                else -> "$known $maybe"
            }
        }

        /** Whether [new] is [old] growing or being corrected, rather than a new stretch of text. */
        private fun continues(old: String, new: String): Boolean {
            if (new.startsWith(old, ignoreCase = true)) return true
            val opening = split(old).take(3)
            return opening.zip(split(new)).count { (a, b) -> a == b } * 2 >= opening.size
        }

        /**
         * Whether [new] is only the start of [old], with half of it or more gone. After a pause Google's last update
         * can be "7" when it already had "7 30 in the evening". One word less is a correction, and so is anything
         * in a short answer: "no" must stay a no, whatever it was taken for before.
         */
        private fun cutsOff(old: String, new: String): Boolean {
            val had = split(old.replace(':', ' '))
            val left = split(new.replace(':', ' '))
            return had.size - left.size >= 2 && left.size * 2 <= had.size && had.take(left.size) == left
        }

        private fun split(text: String) =
            text.lowercase().replace(NOT_WORD, "").split(' ').filter { it.isNotEmpty() }

        private val NOT_WORD = Regex("[^\\p{L}\\p{M}\\p{N} ]")
    }
}

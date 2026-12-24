package com.vkpdeveloper.ftw.assistant

/**
 * The microphone, one stretch of speech at a time. [listen] always ends in
 * exactly one of [Events.onHeard], [Events.onSilence] or [Events.onProblem],
 * unless [cancel] came first; after a cancel nothing more is reported.
 */
internal interface AssistantEar {
    /**
     * @param answering the assistant just asked something, so a short "yes" is
     * expected and silence means the user is done, not that they were unheard.
     */
    fun listen(hints: AssistantTools.SpeechHints, answering: Boolean, events: Events)

    /** The user is done talking: stop now and report the words so far. */
    fun finish()

    /** Drops everything said and lets go of the microphone at once. */
    fun cancel()

    interface Events {
        /** The microphone is really open: only now may the bar say it is listening. */
        fun onReady()

        /** It closed again before anyone spoke and is being reopened; [onReady] follows. */
        fun onReopening()

        /** Loudness, 0 to 1. */
        fun onLevel(level: Float)

        fun onPartial(text: String)

        /** Talking has ended and the last words are being worked out. */
        fun onEnd()

        /** What was said, best guess first; never empty. */
        fun onHeard(alternatives: List<String>)

        /** The microphone worked and nobody spoke, or nothing could be made out. */
        fun onSilence()

        /** The microphone can't be used; [message] says why in plain words. */
        fun onProblem(message: String)
    }
}

/** Reads replies aloud. */
internal interface AssistantVoice {
    /**
     * [onDone] runs once on the main thread when the words are over, or right
     * away when they can't be spoken. It never runs after [stop].
     */
    fun speak(text: String, onDone: () -> Unit)

    fun stop()

    fun release()
}

/** What happens by itself once a reply has been shown and spoken. */
internal enum class NextTurn {
    /** It asked something: open the microphone for the answer. */
    LISTEN,

    /** It is done and there is nothing left to read: the bar goes away. */
    CLOSE,

    /** Leave the answer up, microphone closed. */
    STAY,
}

package com.vkpdeveloper.ftw.assistant

import org.junit.Assert.assertFalse

/** A microphone that hears what the test says. */
internal class FakeEar(private val talking: () -> Boolean) : AssistantEar {
    private var events: AssistantEar.Events? = null
    var answering = false
    var finished = false
    var listens = 0
    val open get() = events != null

    fun events() = requireNotNull(events) { "the microphone is closed" }

    override fun listen(hints: AssistantTools.SpeechHints, answering: Boolean, events: AssistantEar.Events) {
        assertFalse("the microphone would hear the assistant itself", talking())
        this.events = events
        this.answering = answering
        finished = false
        listens++
    }

    override fun finish() {
        finished = true
    }

    override fun cancel() {
        events = null
    }

    fun hear(vararg words: String) = end().onHeard(words.toList())

    fun silence() = end().onSilence()

    private fun end(): AssistantEar.Events {
        val current = events()
        current.onEnd()
        events = null
        return current
    }
}

/** A voice that talks until the test says it is done. */
internal class FakeVoice : AssistantVoice {
    private var onDone: (() -> Unit)? = null
    val said = mutableListOf<String>()
    var saying: String? = null

    override fun speak(text: String, onDone: () -> Unit) {
        said += text
        saying = text
        this.onDone = onDone
    }

    fun finish() {
        val done = onDone
        stop()
        done?.invoke()
    }

    override fun stop() {
        onDone = null
        saying = null
    }

    override fun release() = stop()
}

/** The bar on the screen of someone who is looking at it. */
internal class OpenBar : AssistantLoop.Bar {
    override var present = true
    override var speakAnswers = true
    override val hints = AssistantTools.SpeechHints(emptyList(), emptyList())
    var closed = 0
    /** Each time other apps' sound was paused or let go. */
    val sound = mutableListOf<Boolean>()

    override fun onSpeechEnd() = Unit

    override fun onAnswer() = Unit

    override fun close() {
        closed++
    }

    override fun holdSound(on: Boolean) {
        if ((sound.lastOrNull() ?: false) != on) sound += on
    }
}

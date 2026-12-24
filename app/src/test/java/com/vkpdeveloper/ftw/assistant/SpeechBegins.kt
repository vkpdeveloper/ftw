package com.vkpdeveloper.ftw.assistant

import android.speech.RecognitionListener
import org.robolectric.shadows.ShadowSpeechRecognizer
import org.robolectric.util.ReflectionHelpers

/** The one event Robolectric's recognizer has no trigger for. */
internal fun ShadowSpeechRecognizer.triggerOnBeginningOfSpeech() {
    val state = ReflectionHelpers.getField<Any>(this, "state")
    ReflectionHelpers.getField<RecognitionListener>(state, "recognitionListener").onBeginningOfSpeech()
}

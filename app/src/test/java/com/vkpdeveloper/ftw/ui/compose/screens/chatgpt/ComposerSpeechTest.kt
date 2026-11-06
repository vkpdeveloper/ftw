package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

/** Spoken words fill the composer after what was typed, and never send (C17). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ComposerSpeechTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    // `listening` is Compose state; with a live composition its changes are applied
    // here instead of leaking into the next Compose test in this JVM.
    @get:Rule
    val compose = createComposeRule()

    @Before
    fun speechServiceInstalled() {
        compose.setContent { }
        val service = ComponentName("com.example.speech", "com.example.speech.Service")
        shadowOf(app.packageManager).apply {
            addServiceIfNotPresent(service)
            addIntentFilterForService(service, IntentFilter(RecognitionService.SERVICE_INTERFACE))
        }
    }

    private fun words(text: String) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
    }

    @Test
    fun `heard words follow the typed text and stop on the final result`() {
        val composer = mutableListOf<String>()
        val speech = ComposerSpeech(app) { composer += it }

        speech.start("remind me ")
        assertTrue(speech.listening)
        val recognizer = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        recognizer.triggerOnPartialResults(words("to call"))
        recognizer.triggerOnResults(words("to call mom"))

        assertEquals(listOf("remind me to call", "remind me to call mom"), composer)
        assertFalse(speech.listening)
        compose.waitForIdle()
    }

    @Test
    fun `a second tap stops and late words are dropped`() {
        val composer = mutableListOf<String>()
        val speech = ComposerSpeech(app) { composer += it }

        speech.start("")
        val recognizer = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        speech.stop()
        recognizer.triggerOnResults(words("too late"))

        assertTrue(composer.isEmpty())
        assertFalse(speech.listening)
        compose.waitForIdle()
    }
}

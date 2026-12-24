package com.vkpdeveloper.ftw.assistant

import android.app.Application
import android.content.AttributionSource
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import java.lang.reflect.Proxy
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

/** Voice typing in other apps while CalmOS is the phone's assistant. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class FtwRecognitionServiceTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val google = ComponentName("com.google.android.tts", "com.google.android.tts.Recognition")
    private val service = Robolectric.buildService(FtwRecognitionService::class.java).create().get()
    private val got = mutableListOf<String>()
    private var callerGone = false

    @Before
    fun phoneWithSpeech() = install(google)

    private fun install(service: ComponentName) {
        val packages = shadowOf(context.packageManager)
        packages.addServiceIfNotPresent(service)
        packages.addIntentFilterForService(service, IntentFilter(RecognitionService.SERVICE_INTERFACE))
    }

    /** The other app's side; Android's own callback class can't be made from outside. */
    private fun caller(): RecognitionService.Callback {
        val type = Class.forName("android.speech.IRecognitionListener")
        val listener = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            if (method.name == "asBinder") return@newProxyInstance null as IBinder?
            if (callerGone) throw RemoteException()
            got += method.name + (args?.firstOrNull() as? Int)?.let { " $it" }.orEmpty()
            null
        }
        val constructor = RecognitionService.Callback::class.java.declaredConstructors.first { it.parameterCount == 3 }
        constructor.isAccessible = true
        val source = AttributionSource.Builder(Process.myUid()).build()
        return constructor.newInstance(service, listener, source) as RecognitionService.Callback
    }

    private fun call(name: String, vararg args: Any?) {
        val method = FtwRecognitionService::class.java.declaredMethods.first { it.name == name }
        method.isAccessible = true
        method.invoke(service, *args)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun start(): ShadowSpeechRecognizer {
        call("onStartListening", Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), caller())
        return shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    }

    private val holding: Boolean
        get() = FtwRecognitionService::class.java.getDeclaredField("inner").run {
            isAccessible = true
            get(service) != null
        }

    @Test
    fun `everything the phone's recognizer says reaches the app, then it is let go`() {
        val phone = start()
        phone.triggerOnReadyForSpeech(Bundle())
        phone.triggerOnPartialResults(Bundle())
        phone.triggerOnEndOfSpeech()
        assertTrue(holding)
        phone.triggerOnResults(Bundle())
        assertEquals(listOf("onReadyForSpeech", "onPartialResults", "onEndOfSpeech", "onResults"), got)
        assertFalse(holding)
    }

    @Test
    fun `errors pass through and let go`() {
        start().triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(listOf("onError ${SpeechRecognizer.ERROR_NO_MATCH}"), got)
        assertFalse(holding)
    }

    @Test
    fun `cancel lets go and nothing more reaches the app`() {
        val phone = start()
        call("onCancel", caller())
        assertFalse(holding)
        runCatching { phone.triggerOnResults(Bundle()) }
        assertEquals(emptyList<String>(), got)
    }

    @Test
    fun `an app that went away doesn't leave the microphone open`() {
        val phone = start()
        callerGone = true
        phone.triggerOnPartialResults(Bundle())
        assertFalse(holding)
    }

    @Test
    fun `an app asking about a language hears what the phone's recognizer says`() {
        val asked = ask()
        shadowOf(asked).triggerSupportResult(RecognitionSupport.Builder().addInstalledOnDeviceLanguage("en-IN").build())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals("answered once", listOf("onSupportResult [en-IN]"), got)
    }

    @Test
    fun `a recognizer that never answers about a language is let go`() {
        val asked = ask()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertTrue(shadowOf(asked).isDestroyed)
        assertEquals(listOf("onError ${SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT}"), got)
    }

    private fun ask(): SpeechRecognizer {
        val type = Class.forName("android.speech.IRecognitionSupportCallback")
        val asker = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            when (val said = args?.firstOrNull()) {
                is RecognitionSupport -> got += method.name + " " + said.installedOnDeviceLanguages
                is Int -> got += method.name + " " + said
            }
            null
        }
        val constructor = RecognitionService.SupportCallback::class.java.getDeclaredConstructor(type)
        constructor.isAccessible = true
        call("onCheckRecognitionSupport", Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), constructor.newInstance(asker))
        return ShadowSpeechRecognizer.getLatestSpeechRecognizer()
    }

    @Test
    fun `it never hands the microphone to another CalmOS`() {
        shadowOf(context.packageManager).removeService(google)
        install(ComponentName("com.vkpdeveloper.ftw.debug", FtwRecognitionService::class.java.name))
        assertNull(PhoneRecognizer.component(context))
        call("onStartListening", Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), caller())
        assertEquals(listOf("onError ${SpeechRecognizer.ERROR_CLIENT}"), got)
    }
}

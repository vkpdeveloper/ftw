package com.vkpdeveloper.ftw.analytics

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AnalyticsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = Prefs(context)

    init {
        Analytics.serial = Dispatchers.Unconfined
    }

    private class FakeBackend : Analytics.Backend {
        var started = false
        val events = mutableListOf<Pair<String, Map<String, Any>>>()
        override fun start(context: Context) { started = true }
        override fun stop() { started = false }
        override fun capture(event: String, properties: Map<String, Any>) { events += event to properties }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun offNeverStartsAndTurningOffStopsSending() {
        val backend = FakeBackend()
        Analytics.backend = backend
        prefs.shareUsage = false
        Analytics.start(context)
        idle()

        Analytics.use(context, Analytics.Feature.CALCULATOR, Analytics.Source.SEARCH)
        assertFalse(backend.started)
        assertTrue(backend.events.isEmpty())

        prefs.shareUsage = true
        idle()
        assertTrue(backend.started)
        Analytics.use(context, Analytics.Feature.CALCULATOR, Analytics.Source.SEARCH)
        Analytics.use(context, Analytics.Feature.CALCULATOR, Analytics.Source.HOME)
        assertEquals(listOf(true, false), backend.events.map { it.second["first_use"] })

        prefs.shareUsage = false
        idle()
        assertFalse(backend.started)
        Analytics.use(context, Analytics.Feature.HABIT_DONE, Analytics.Source.HOME)
        Analytics.aiRequest(
            Analytics.AiSurface.CHAT, Analytics.AiInput.TYPED, Analytics.AiRuntime.CLOUD,
            Analytics.AiOutcome.SUCCESS, listOf("set_alarm"), 10,
        )
        assertEquals(2, backend.events.size)
    }

    @Test
    fun onlySchemaKeysAndSafeSdkKeysPass() {
        val sent = Analytics.allowed(
            mapOf(
                "feature" to "calculator",
                "\$app_version" to "0.0.70",
                "query" to "what i typed",
                "\$ip" to "1.2.3.4",
                "\$device_name" to "lynx",
                "\$device_model" to "Pixel",
                "\$network_carrier" to "Jio",
                "package" to "com.example",
            ),
        )
        assertEquals(setOf("feature", "\$app_version"), sent.keys)
    }

    @Test
    fun aiRequestKeepsOnlyToolNames() {
        val backend = FakeBackend()
        Analytics.backend = backend
        prefs.shareUsage = true
        Analytics.start(context)
        idle()
        Analytics.aiRequest(
            Analytics.AiSurface.ASSISTANT, Analytics.AiInput.VOICE, Analytics.AiRuntime.ON_DEVICE,
            Analytics.AiOutcome.SUCCESS, listOf("set_alarm", "call mom at 5", "set_alarm"), 120,
        )
        val (event, props) = backend.events.single()
        assertEquals("ai_request", event)
        assertEquals(listOf("set_alarm"), props["tools"])
        assertEquals("on_device", props["runtime"])
        assertEquals("voice", props["input"])
    }
}

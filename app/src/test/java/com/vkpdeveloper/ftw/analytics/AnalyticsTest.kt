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

    private var switchApplied = 0

    init {
        Analytics.serial = Dispatchers.Unconfined
        Analytics.onSwitchApplied = { switchApplied++ }
    }

    private class FakeBackend : Analytics.Backend {
        var started = false
        val events = mutableListOf<Pair<String, Map<String, Any>>>()
        override fun start(context: Context) { started = true }
        override fun stop() { started = false }
        override fun capture(event: String, properties: Map<String, Any>) { events += event to properties }
        override fun distinctId(): String? = if (started) "019a6f2e-1c2b-7d3e-8f40-123456789abc" else null
    }

    private fun startedWith(share: Boolean): FakeBackend {
        val backend = FakeBackend()
        Analytics.backend = backend
        Analytics.start(context)
        // Analytics is one object across tests: go through off so this backend sees the start.
        prefs.shareUsage = false
        idle()
        prefs.shareUsage = share
        idle()
        return backend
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
    fun newInstallWaitsToBeAskedButOlderInstallsKeepSharing() {
        val backend = FakeBackend()
        Analytics.backend = backend
        // Never opened and no choice saved: a new install.
        Analytics.start(context)
        idle()
        assertFalse(backend.started)

        // Opened before the tour asked, with no choice saved: on, as it always was.
        prefs.firstOpen = false
        Analytics.start(context)
        idle()
        assertTrue(backend.started)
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

    @Test
    fun companionHelloCarriesTheIdOnlyWhileOn() {
        startedWith(share = true)
        assertEquals(true to "019a6f2e-1c2b-7d3e-8f40-123456789abc", Analytics.companionUsage())

        val before = switchApplied
        prefs.shareUsage = false
        idle()
        // Off: the computer is told to stay quiet and gets no id.
        assertEquals(false to null, Analytics.companionUsage())
        assertEquals(before + 1, switchApplied)
    }

    @Test
    fun everyEventSaysAndroid() {
        val backend = startedWith(share = true)
        Analytics.computerPaired("macos")
        Analytics.computerPaired("Vaibhav's MacBook")
        Analytics.companionSetting(Analytics.CompanionSetting.PHOTOS, false)
        assertTrue(backend.events.all { it.second["platform"] == "android" })
        assertEquals(listOf("macos", "other"), backend.events.take(2).map { it.second["computer_os"] })
        assertEquals("photos", backend.events[2].second["setting"])
    }

    @Test
    fun computerUseCountsOncePerFeaturePerDay() {
        val backend = startedWith(share = true)
        repeat(30) { Analytics.computerUse(context, Analytics.Feature.COMPUTER_PHOTOS) }
        Analytics.computerUse(context, Analytics.Feature.COMPUTER_SMS)
        assertEquals(
            listOf("computer_photos", "computer_sms"),
            backend.events.filter { it.first == "feature_used" }.map { it.second["feature"] },
        )
        assertTrue(backend.events.all { it.second["source"] == "computer" })
    }
}

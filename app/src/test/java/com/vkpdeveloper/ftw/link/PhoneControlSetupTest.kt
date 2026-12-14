package com.vkpdeveloper.ftw.link

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.link.PhoneControlSetup.State
import com.vkpdeveloper.ftw.link.PhoneControlSetup.Step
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
class PhoneControlSetupTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun states(
        consent: Boolean,
        serviceOn: Boolean,
        switchOn: Boolean,
        restricted: Boolean = false,
        marked: Boolean = false,
    ): Map<Step, State> = PhoneControlSetup.steps(consent, serviceOn, switchOn, restricted, marked).associate { it.step to it.state }

    @Test
    fun `before consent only the disclosure can be answered`() {
        val s = states(consent = false, serviceOn = false, switchOn = false, restricted = true)
        assertEquals(State.ACTIVE, s[Step.ACCEPT])
        assertEquals(State.WAITING, s[Step.ACCESSIBILITY])
        assertEquals(State.WAITING, s[Step.RESTRICTED])
        assertEquals(State.WAITING, s[Step.READY])
    }

    @Test
    fun `the service on without consent does not tick anything after the disclosure`() {
        val s = states(consent = false, serviceOn = true, switchOn = true)
        assertEquals(State.ACTIVE, s[Step.ACCEPT])
        assertEquals(State.WAITING, s[Step.ACCESSIBILITY])
        assertEquals(State.WAITING, s[Step.READY])
    }

    @Test
    fun `after consent the accessibility step is next`() {
        val s = states(consent = true, serviceOn = false, switchOn = true)
        assertEquals(State.DONE, s[Step.ACCEPT])
        assertEquals(State.ACTIVE, s[Step.ACCESSIBILITY])
        assertEquals(State.WAITING, s[Step.READY])
    }

    @Test
    fun `everything on ticks every step`() {
        val s = states(consent = true, serviceOn = true, switchOn = true, restricted = true)
        assertTrue(s.values.all { it == State.DONE })
        assertTrue(PhoneControlSetup.complete(consent = true, serviceOn = true, switchOn = true))
    }

    @Test
    fun `the service on with the switch off leaves the last step to do`() {
        val s = states(consent = true, serviceOn = true, switchOn = false)
        assertEquals(State.DONE, s[Step.ACCESSIBILITY])
        assertEquals(State.ACTIVE, s[Step.READY])
        assertFalse(PhoneControlSetup.complete(consent = true, serviceOn = true, switchOn = false))
    }

    @Test
    fun `restricted settings is listed only when it applies`() {
        val steps = PhoneControlSetup.steps(consent = true, serviceOn = false, switchOn = false, restricted = false)
        assertFalse(steps.any { it.step == Step.RESTRICTED })
        assertEquals(listOf(Step.ACCEPT, Step.ACCESSIBILITY, Step.READY), steps.map { it.step })
    }

    @Test
    fun `restricted settings ticks when the service comes on or the person says so, never by itself`() {
        assertEquals(State.ACTIVE, states(consent = true, serviceOn = false, switchOn = false, restricted = true)[Step.RESTRICTED])
        assertEquals(State.DONE, states(consent = true, serviceOn = true, switchOn = false, restricted = true)[Step.RESTRICTED])
        assertEquals(State.DONE, states(consent = true, serviceOn = false, switchOn = false, restricted = true, marked = true)[Step.RESTRICTED])
        assertEquals(State.WAITING, states(consent = false, serviceOn = false, switchOn = false, restricted = true, marked = true)[Step.RESTRICTED])
    }

    @Test
    fun `restricted settings apply to installs outside the Play Store on Android 13 and newer`() {
        assertTrue(PhoneControlSetup.restrictedSettingsApply(33, "com.google.android.packageinstaller"))
        assertTrue(PhoneControlSetup.restrictedSettingsApply(36, null))
        assertFalse(PhoneControlSetup.restrictedSettingsApply(36, PhoneControlSetup.PLAY_STORE))
        assertFalse(PhoneControlSetup.restrictedSettingsApply(32, "com.google.android.packageinstaller"))
        assertFalse(PhoneControlSetup.restrictedSettingsApply(24, null))
    }

    @Test
    fun `the Play build never shows the restricted settings step`() {
        assertFalse(PhoneControlSetup.restrictedSettingsApply(36, null, fullBuild = false))
        assertFalse(PhoneControlSetup.restrictedSettingsApply(33, "com.google.android.packageinstaller", fullBuild = false))
        assertTrue(PhoneControlSetup.restrictedSettingsApply(33, "com.google.android.packageinstaller", fullBuild = true))
    }

    @Test
    fun `reading the installer never throws`() {
        PhoneControlSetup.installer(app)
        PhoneControlSetup.restrictedSettingsApply(app)
    }

    @Test
    fun `accessibility opens the service's own page`() {
        PhoneControlSetup.openAccessibility(app)
        val started: Intent = shadowOf(app).nextStartedActivity
        assertEquals(PhoneControlSetup.ACTION_ACCESSIBILITY_DETAILS, started.action)
        val component = ComponentName.unflattenFromString(started.getStringExtra(Intent.EXTRA_COMPONENT_NAME)!!)
        assertEquals(ComponentName(app, com.vkpdeveloper.ftw.helper.MyAccessibilityService::class.java), component)
    }

    @Test
    fun `app info opens this app's page`() {
        PhoneControlSetup.openAppInfo(app)
        val started = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals(app.packageName, started.data?.schemeSpecificPart)
    }
}

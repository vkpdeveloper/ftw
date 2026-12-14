package com.vkpdeveloper.ftw.link

import android.app.Application
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PhoneControlServiceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun enabled(value: String?) {
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, value)
    }

    @Test
    fun `the full name in Android's list counts as on`() {
        enabled("other.app/.Service:${app.packageName}/com.vkpdeveloper.ftw.helper.MyAccessibilityService")
        assertTrue(PhoneControlService.enabledInSettings(app))
    }

    @Test
    fun `stray spaces around an entry still count as on`() {
        enabled("other.app/.Service: ${app.packageName}/com.vkpdeveloper.ftw.helper.MyAccessibilityService ")
        assertTrue(PhoneControlService.enabledInSettings(app))
    }

    @Test
    fun `the old separate control service no longer counts`() {
        enabled("${app.packageName}/com.vkpdeveloper.ftw.link.PhoneControlService")
        assertFalse(PhoneControlService.enabledInSettings(app))
    }

    @Test
    fun `nothing on is off`() {
        enabled(null)
        assertFalse(PhoneControlService.enabledInSettings(app))
    }
}

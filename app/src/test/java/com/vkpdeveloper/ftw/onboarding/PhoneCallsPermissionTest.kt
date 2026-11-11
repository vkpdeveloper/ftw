package com.vkpdeveloper.ftw.onboarding

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PhoneCallsPermissionTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = Prefs(app)

    @Test
    fun callsStayOnWithoutDialPermission() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS)
        assertTrue(PermissionStatus.isGranted(app, prefs, Capability.PHONE_CALLS))
    }

    @Test
    fun callsNeedRingingPermissions() {
        shadowOf(app).grantPermissions(Manifest.permission.CALL_PHONE)
        assertFalse(PermissionStatus.isGranted(app, prefs, Capability.PHONE_CALLS))
    }
}

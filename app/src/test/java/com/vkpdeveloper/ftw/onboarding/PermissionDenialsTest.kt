package com.vkpdeveloper.ftw.onboarding

import android.os.Build
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionDenialsTest {
    @Test
    fun `a first refusal that Android will ask about again is not for good`() {
        assertFalse(PermissionDenials.wontAskAgain(rationaleBefore = false, rationaleAfter = true, askedBefore = false))
    }

    @Test
    fun `a first dialog that was only dismissed is not for good`() {
        assertFalse(PermissionDenials.wontAskAgain(rationaleBefore = false, rationaleAfter = false, askedBefore = false))
    }

    @Test
    fun `a second refusal is for good`() {
        assertTrue(PermissionDenials.wontAskAgain(rationaleBefore = true, rationaleAfter = false, askedBefore = true))
        assertTrue(PermissionDenials.wontAskAgain(rationaleBefore = true, rationaleAfter = false, askedBefore = false))
    }

    @Test
    fun `asking again after a refusal for good is for good`() {
        assertTrue(PermissionDenials.wontAskAgain(rationaleBefore = false, rationaleAfter = false, askedBefore = true))
    }

    @Test
    fun `the App info line names Android's own setting`() {
        assertEquals(
            "Turn on Contacts for CalmOS in App info > Permissions.",
            PermissionDenials.appInfoLine(Capability.CONTACTS, "CalmOS", Build.VERSION_CODES.UPSIDE_DOWN_CAKE),
        )
        assertEquals(
            "Turn on Photos and videos for CalmOS in App info > Permissions.",
            PermissionDenials.appInfoLine(Capability.PHOTOS, "CalmOS", Build.VERSION_CODES.TIRAMISU),
        )
        assertEquals(
            "Turn on Files and media for CalmOS in App info > Permissions.",
            PermissionDenials.appInfoLine(Capability.PHOTOS, "CalmOS", Build.VERSION_CODES.Q),
        )
        assertEquals(
            "Turn on notifications for CalmOS in App info > Notifications.",
            PermissionDenials.appInfoLine(Capability.POST_NOTIFICATIONS, "CalmOS", Build.VERSION_CODES.TIRAMISU),
        )
    }
}

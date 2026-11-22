package com.vkpdeveloper.ftw.helper

import android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS
import android.app.NotificationManager.INTERRUPTION_FILTER_ALL
import android.app.NotificationManager.INTERRUPTION_FILTER_NONE
import android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
import android.app.NotificationManager.INTERRUPTION_FILTER_UNKNOWN
import android.os.Build.VERSION_CODES.TIRAMISU
import android.os.Build.VERSION_CODES.VANILLA_ICE_CREAM
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepModeDndTest {

    @Test
    fun `before Android 15 the user's own DND is left on at both ends`() {
        listOf(INTERRUPTION_FILTER_PRIORITY, INTERRUPTION_FILTER_NONE, INTERRUPTION_FILTER_ALARMS).forEach {
            assertTrue(DeepModeManager.keepsUserDnd(TIRAMISU, it))
        }
    }

    @Test
    fun `before Android 15 with DND off the session turns it on and off`() {
        assertFalse(DeepModeManager.keepsUserDnd(TIRAMISU, INTERRUPTION_FILTER_ALL))
        assertFalse(DeepModeManager.keepsUserDnd(TIRAMISU, INTERRUPTION_FILTER_UNKNOWN))
    }

    @Test
    fun `from Android 15 the session always uses its own rule`() {
        assertFalse(DeepModeManager.keepsUserDnd(VANILLA_ICE_CREAM, INTERRUPTION_FILTER_PRIORITY))
        assertFalse(DeepModeManager.keepsUserDnd(VANILLA_ICE_CREAM, INTERRUPTION_FILTER_ALL))
    }
}

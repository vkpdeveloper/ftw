package com.vkpdeveloper.ftw.assistant

import android.app.Application
import android.content.Intent
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsPane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Any app can start ftw's MainActivity, so the Settings pages it can open from outside are an allow list. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DockHandoffPaneTest {

    private fun asking(pane: String) = Intent().putExtra(DockHandoff.EXTRA_SETTINGS_PANE, pane)

    @Test
    fun `computers can be opened from outside`() {
        assertEquals(SettingsPane.COMPUTERS, DockHandoff.requestedPane(asking("COMPUTERS")))
    }

    @Test
    fun `pages behind the screen lock or anything else cannot`() {
        assertNull(DockHandoff.requestedPane(asking("APP_LOCK")))
        assertNull(DockHandoff.requestedPane(asking("SYSTEM")))
        assertNull(DockHandoff.requestedPane(asking("computers")))
        assertNull(DockHandoff.requestedPane(Intent()))
    }
}

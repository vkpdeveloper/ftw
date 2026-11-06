package com.vkpdeveloper.ftw.helper

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// A plain Application: the app's own one starts background work on create.
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SettingsHelperTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @After
    fun clear() = SettingsHelper.clearCache()

    @Test
    fun `drawer search finds App lock`() {
        for (query in listOf("app lock", "lock apps", "applock")) {
            val first = SettingsHelper.searchSettings(context, query).first()
            assertEquals(query, "App lock", first.label)
            assertEquals(query, SettingsHelper.ACTION_OPEN_APP_LOCK, first.intent.action)
        }
    }
}

package com.vkpdeveloper.ftw.assistant

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AssistantDeepModeTest {

    @Test
    fun `the assistant leaves a running session for home to end`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val prefs = Prefs(context)
        prefs.deepModeActive = true
        prefs.deepModeStartedAt = 1_000L

        val output = AssistantTools(context) { true }
            .execute("set_deep_mode", JSONObject().put("active", false).put("description", JSONObject.NULL))

        assertEquals("end_on_home", output.getJSONObject("error").getString("code"))
        assertTrue(prefs.deepModeActive)
        assertEquals(1_000L, prefs.deepModeStartedAt)
    }
}

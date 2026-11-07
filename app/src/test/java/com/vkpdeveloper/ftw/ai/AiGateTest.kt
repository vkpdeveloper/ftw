package com.vkpdeveloper.ftw.ai

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AiGateTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = Prefs(context)

    @Test
    fun `before the switch existed the level follows chat and the old assistant switch`() {
        assertEquals(AiMode.OFF, prefs.aiMode)
        context.getSharedPreferences("com.vkpdeveloper.ftw", 0).edit()
            .putBoolean(Prefs.LEGACY_ASSISTANT_ENABLED, true).commit()
        assertEquals(AiMode.LOCAL, prefs.aiMode)
        prefs.chatGptEnabled = true
        assertEquals(AiMode.ON, prefs.aiMode)
    }

    @Test
    fun `only on keeps chat, and only off turns AI off`() {
        prefs.chatGptEnabled = true
        AiGate.setMode(context, AiMode.LOCAL)
        assertFalse(prefs.chatGptEnabled)
        assertFalse(AiGate.cloudAllowed(context))
        assertTrue(AiGate.isOn(context))

        AiGate.setMode(context, AiMode.OFF)
        assertFalse(AiGate.isOn(context))

        AiGate.setMode(context, AiMode.ON)
        assertTrue(prefs.chatGptEnabled)
    }

    @Test
    fun `a scope that is off drops its tools and nothing else`() {
        AiGate.setMode(context, AiMode.ON)
        prefs.aiScopesOff = setOf(AiScope.MONEY)
        val tools = JSONArray().apply {
            listOf("get_spend_summary", "list_tasks", "set_alarm").forEach { put(JSONObject().put("name", it)) }
        }
        val kept = AiGate.filterTools(context, tools)
        assertEquals(listOf("list_tasks", "set_alarm"), List(kept.length()) { kept.getJSONObject(it).getString("name") })
        assertFalse(AiGate.toolAllowed(context, "get_spend_summary"))
        assertFalse(AiGate.allows(context, AiScope.MONEY))
        assertTrue(AiGate.allows(context, AiScope.TASKS))
    }

    @Test
    fun `config json keeps the level and scopes, and an old file leaves them alone`() {
        val config = AppConfig(ai = AiConfig(AiMode.LOCAL, setOf(AiScope.HEALTH)))
        val read = AppConfig.fromJson(JSONObject(config.toJson().toString()))
        assertEquals(AiConfig(AiMode.LOCAL, setOf(AiScope.HEALTH)), read.ai)
        assertNull(AppConfig.fromJson(JSONObject()).ai)
        assertNull(AiConfig.fromJson(JSONObject().put("mode", "loud")))
    }
}

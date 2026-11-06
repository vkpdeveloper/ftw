package com.vkpdeveloper.ftw.chatgpt.tools

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.ai.AiMode
import com.vkpdeveloper.ftw.ai.AiReceipts
import com.vkpdeveloper.ftw.ai.AiSettings
import com.vkpdeveloper.ftw.ai.AiTrust
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.config.ChatGptConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.logs.QuickLogEntry
import com.vkpdeveloper.ftw.logs.QuickLogRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "Always allow logs" on the approval card (C40). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AlwaysAllowLogsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val logs = QuickLogRepository(app)
    private val water = """{"kind":"water","value":2,"note":null,"exercise":null}"""

    @Before
    fun aiOn() {
        AiSettings(app).mode = AiMode.ON
    }

    private fun waterLogs() = logs.readEntries("water", null, null, 10).getOrThrow().entries

    @Test
    fun `a trusted log runs without a card and its Undo removes the entry`() = runBlocking {
        val tools = ChatGptToolExecutor(app)
        val asked = JSONObject(tools.executeOutput("append_log", water))
        assertEquals("approval_required", asked.getJSONObject("error").getString("code"))

        AiTrust.set(app, AiTrust.LOGS, allowed = true)
        val ran = JSONObject(tools.executeOutput("append_log", water))
        assertTrue(ran.toString(), ran.getBoolean("ok"))
        assertNull("undo data never reaches the model", ran.getJSONObject("data").optJSONObject("undo"))
        val receipt = ran.getJSONObject("receipt")
        assertEquals("Logged water 2.", receipt.getString("text"))
        assertTrue(receipt.getBoolean("undo"))
        assertEquals(1, waterLogs().size)

        assertTrue(AiReceipts.undo(app, receipt.getLong("id")))
        assertEquals(0, waterLogs().size)
        assertFalse("undone once", AiReceipts.undo(app, receipt.getLong("id")))

        AiTrust.set(app, AiTrust.LOGS, allowed = false)
        assertEquals(
            "approval_required",
            JSONObject(tools.executeOutput("append_log", water)).getJSONObject("error").getString("code"),
        )
    }

    @Test
    fun `undoing a workout set keeps the sets before it`() {
        val now = System.currentTimeMillis()
        val set = QuickLogEntry("workout", 10.0, null, "workout 10 pushups", "pushups")
        logs.append(set, now - 2_000).getOrThrow()
        logs.append(set, now).getOrThrow()

        assertTrue(logs.remove("workout", now).getOrThrow())

        val left = logs.readEntries("workout", null, null, 10).getOrThrow().entries
        assertEquals(listOf(1), left.map { it.set })
        assertFalse(logs.remove("workout", now).getOrThrow())
    }

    @Test
    fun `trust lives in config json and unknown groups are dropped`() {
        Prefs(app).chatGptAlwaysAllow = setOf("logs")
        assertEquals(listOf("logs"), AppConfigStore.live(app).chatGpt.alwaysAllow)

        val read = ChatGptConfig.fromJson(JSONObject().put("alwaysAllow", org.json.JSONArray(listOf("logs", "delete_tasks"))))
        assertEquals(listOf("logs"), read.alwaysAllow)
        assertEquals(listOf("logs"), ChatGptConfig.fromJson(read.toJson()).alwaysAllow)
    }
}

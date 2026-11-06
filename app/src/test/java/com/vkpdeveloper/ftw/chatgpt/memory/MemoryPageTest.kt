package com.vkpdeveloper.ftw.chatgpt.memory

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.ai.AiMode
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiSettings
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolExecutor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.memoryMatches
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Memory page and its Pause switch (N66, C05). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MemoryPageTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val memories = MemoryRepository(app)
    private val settings = AiSettings(app)

    @Before
    fun aiOn() {
        settings.mode = AiMode.ON
    }

    @Test
    fun `the page lists newest first and forget everything empties it`() = runBlocking {
        memories.remember("cat_name", "Cat's name", "Mochi", nowEpochMs = 1)
        memories.remember("diet", "Diet", "Vegetarian", nowEpochMs = 2)

        assertEquals(listOf("diet", "cat_name"), memories.all().map { it.key })

        memories.forgetAll()
        assertEquals(emptyList<MemoryEntry>(), memories.all())
    }

    @Test
    fun `search matches every word in question or answer`() {
        val entries = listOf(
            MemoryEntry("cat_name", "Cat's name", "Mochi", 1),
            MemoryEntry("gym_days", "Gym days", "Tue and Thu, 7 AM", 2),
        )
        assertEquals(listOf("cat_name"), memoryMatches(entries, "mochi").map { it.key })
        assertEquals(listOf("gym_days"), memoryMatches(entries, "gym thu").map { it.key })
        assertEquals(2, memoryMatches(entries, " ").size)
    }

    @Test
    fun `paused memory is not read, saved or offered, but can be forgotten`() = runBlocking {
        memories.remember("cat_name", "Cat's name", "Mochi")
        settings.scopes = settings.scopes - AiScope.MEMORY
        val tools = ChatGptToolExecutor(app)

        listOf(
            "recall_memories" to """{"limit":5}""",
            "remember_memory" to """{"key":"diet","question":"Diet","answer":"Vegetarian"}""",
            "suggest_memory" to """{"key":"diet","question":"Diet","answer":"Vegetarian"}""",
        ).forEach { (name, args) ->
            val output = JSONObject(tools.executeOutput(name, args, userApproved = true))
            assertEquals(name, "memory_paused", output.getJSONObject("error").getString("code"))
        }
        assertEquals("", memories.promptContext())

        val forgot = JSONObject(tools.executeOutput("forget_memory", """{"key":"cat_name"}""", userApproved = true))
        assertTrue(forgot.toString(), forgot.getBoolean("ok"))
        assertEquals(emptyList<MemoryEntry>(), memories.all())
    }
}

package com.vkpdeveloper.ftw.assistant

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import com.vkpdeveloper.ftw.tasks.TasksRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AssistantTasksTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val repo = TasksRepository(context)
    private val tools = AssistantTools(context) { true }

    @Before
    fun workManager() {
        // Saving a task schedules the Drive mirror.
        if (!WorkManager.isInitialized()) WorkManager.initialize(context, Configuration.Builder().setExecutor { it.run() }.build())
    }

    @Test
    fun `a clear match is finished, close ones ask which`() = runBlocking {
        repo.add("Buy milk")
        repo.add("Call the bank")
        val done = tools.execute("finish_task", JSONObject().put("query", "buy milk"))
        assertEquals("I've ticked off \"Buy milk\".", done.getJSONObject("data").getString("message"))
        assertTrue(repo.todayTasks().single { it.text == "Buy milk" }.done)

        repo.add("Pay rent")
        repo.add("Pay fees")
        val ask = tools.execute("finish_task", JSONObject().put("query", "pay"))
        assertTrue(ask.getJSONObject("data").getBoolean("confirmation"))
        assertEquals(2, ask.getJSONObject("data").getJSONArray("choices").length())
        assertFalse(repo.todayTasks().any { it.text.startsWith("Pay") && it.done })
    }

    @Test
    fun `no close task changes nothing`() = runBlocking {
        repo.add("Buy milk")
        val output = tools.execute("finish_task", JSONObject().put("query", "renew passport"))
        assertEquals("task_not_found", output.getJSONObject("error").getString("code"))
        assertFalse(repo.todayTasks().single().done)
    }
}

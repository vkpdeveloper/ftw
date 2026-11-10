package com.vkpdeveloper.ftw.tasks

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TasksRolloverTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val repo = TasksRepository(context)

    @Before
    fun setUp() {
        // A move enqueues the folder mirror.
        runCatching { WorkManager.initialize(context, Configuration.Builder().setExecutor { it.run() }.build()) }
    }

    @Test
    fun `a pass is skipped until an earlier day changes, then picks the change up`() = runBlocking {
        TasksStore.write(context, YESTERDAY, listOf(TaskItem(id = "a", text = "done already", done = true)))
        assertEquals(emptyList<String>(), repo.todayTasks(TODAY).map { it.text })

        // Edited behind the repository's back, as a restore does: the file's size and time change.
        TasksStore.write(context, YESTERDAY, listOf(TaskItem(id = "b", text = "still open")))
        TasksStore.file(context, YESTERDAY).setLastModified(System.currentTimeMillis() + 5_000)
        assertEquals(listOf("still open"), repo.todayTasks(TODAY).map { it.text })

        // Carried once only.
        assertEquals(listOf("still open"), repo.todayTasks(TODAY).map { it.text })
    }

    private companion object {
        const val TODAY = "2026-07-25"
        const val YESTERDAY = "2026-07-24"
    }
}

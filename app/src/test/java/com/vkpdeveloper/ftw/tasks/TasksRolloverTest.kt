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

    @Test
    fun `with nothing open earlier, a change today doesn't read the earlier days again`() = runBlocking {
        TasksStore.write(context, YESTERDAY, listOf(TaskItem(id = "a", text = "closed", done = true)))
        assertEquals(emptyList<String>(), repo.todayTasks(TODAY).map { it.text })

        // An open task put there with the same size and time shows only if the file is read again.
        val file = TasksStore.file(context, YESTERDAY)
        val size = file.length()
        val time = file.lastModified()
        TasksStore.write(context, YESTERDAY, listOf(TaskItem(id = "a", text = "opens")))
        file.setLastModified(time)
        assertEquals(size, file.length())

        repo.add("new", TODAY)
        assertEquals(listOf("new"), repo.todayTasks(TODAY).map { it.text })

        // Once the earlier file looks edited, it is read.
        file.setLastModified(time + 5_000)
        assertEquals(listOf("new", "opens"), repo.todayTasks(TODAY).map { it.text })
    }

    @Test
    fun `a task that didn't fit rolls over when today gets room`() = runBlocking {
        TasksStore.write(context, YESTERDAY, listOf(TaskItem(id = "a", text = "left over")))
        TasksStore.write(context, TODAY, fullDay())
        assertEquals(FULL_DAY, repo.todayTasks(TODAY).map { it.text })

        repo.rename("0", "renamed", TODAY)
        assertEquals(listOf("renamed") + FULL_DAY.drop(1), repo.todayTasks(TODAY).map { it.text })

        repo.delete("0", TODAY)
        assertEquals(FULL_DAY.drop(1) + "left over", repo.todayTasks(TODAY).map { it.text })
    }

    @Test
    fun `a new day rolls over the same files again`() = runBlocking {
        TasksStore.write(context, YESTERDAY, listOf(TaskItem(id = "a", text = "left over")))
        TasksStore.write(context, TODAY, fullDay())
        assertEquals(FULL_DAY, repo.todayTasks(TODAY).map { it.text })

        assertEquals(listOf("left over") + FULL_DAY.dropLast(1), repo.todayTasks(TOMORROW).map { it.text })
    }

    @Test
    fun `tasks roll over from up to 14 days back`() = runBlocking {
        TasksStore.write(context, "2026-07-10", listOf(TaskItem(id = "a", text = "15 days old")))
        TasksStore.write(context, "2026-07-11", listOf(TaskItem(id = "b", text = "14 days old")))
        assertEquals(listOf("14 days old"), repo.todayTasks(TODAY).map { it.text })
    }

    private fun fullDay() = FULL_DAY.mapIndexed { i, text -> TaskItem(id = "$i", text = text, order = i) }

    private companion object {
        const val TODAY = "2026-07-25"
        const val YESTERDAY = "2026-07-24"
        const val TOMORROW = "2026-07-26"
        val FULL_DAY = List(TasksRepository.MAX_TASKS_PER_DAY) { "task $it" }
    }
}

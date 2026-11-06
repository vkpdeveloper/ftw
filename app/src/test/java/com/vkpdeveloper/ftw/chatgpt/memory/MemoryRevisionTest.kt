package com.vkpdeveloper.ftw.chatgpt.memory

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An edit to memory.md from outside the app reaches the next prompt (C45). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MemoryRevisionTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `a file changed outside the app changes the revision`() = runBlocking {
        val memories = MemoryRepository(app)
        memories.remember("cat_name", "Cat's name", "Mochi")
        val before = memories.revision()

        val file = app.filesDir.walkTopDown().single { it.name == "memory.md" }
        file.writeText(file.readText().replace("Mochi", "Miso the cat"))

        assertNotEquals(before, memories.revision())
    }
}

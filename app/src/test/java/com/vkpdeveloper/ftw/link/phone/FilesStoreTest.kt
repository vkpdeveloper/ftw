package com.vkpdeveloper.ftw.link.phone

import android.app.Application
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FilesStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var folder: File

    @Before
    fun setUp() {
        folder = File(Environment.getExternalStorageDirectory(), "liststest").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    @Test
    fun `a big folder comes back whole, sorted by name, in one reply`() {
        repeat(1203) { File(folder, "f${1202 - it}.txt").writeText("x".repeat(it % 7)) }
        File(folder, "B folder").mkdir()
        File(folder, "a.txt").writeText("hello")

        val reply = FilesStore.list(context, folder.canonicalPath)
        assertEquals(folder.canonicalPath, reply.getString("path"))
        val entries = reply.getJSONArray("entries")
        assertEquals(1205, entries.length())
        val names = (0 until entries.length()).map { entries.getJSONObject(it).getString("name") }
        assertEquals(names.sortedWith(String.CASE_INSENSITIVE_ORDER), names)
        assertEquals(listOf("a.txt", "B folder"), names.take(2))

        val file = entries.getJSONObject(0)
        assertFalse(file.getBoolean("dir"))
        assertEquals(5L, file.getLong("size"))
        assertEquals(File(folder, "a.txt").lastModified() / 1000, file.getLong("modified") / 1000)
        assertEquals(File(folder.canonicalFile, "a.txt").path, file.getString("path"))

        val dir = entries.getJSONObject(1)
        assertTrue(dir.getBoolean("dir"))
        assertEquals(0L, dir.getLong("size"))
        assertFalse(dir.has("mime"))
    }
}

package com.vkpdeveloper.ftw.link.phone

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.link.LinkError
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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

    @Test
    fun `a file still arriving stays where it is, and so does its folder`() {
        val made = JSONObject(FilesStore.create(context, folder.path, "big.zip")).getString("path")
        listOf(made, folder.path).forEach { path ->
            assertEquals("busy", assertThrows(LinkError::class.java) { FilesStore.delete(context, arrayOf(path)) }.code)
        }
        FilesStore.arrived(made)
        assertEquals(1, FilesStore.delete(context, arrayOf(made)))
    }

    @Test
    fun `replacing keeps the old one in the Trash and refuses one still arriving`() {
        val trash = FilesTrash(FilesStore.rootFiles(context))
        val old = File(folder, "a.txt").apply { writeText("old") }
        val new = JSONObject(FilesStore.create(context, folder.path, "a.txt")).getString("path")
        assertEquals("a (1).txt", File(new).name)
        assertEquals("busy", assertThrows(LinkError::class.java) { FilesStore.replace(context, trash, new, "a.txt") }.code)
        assertEquals("old", old.readText())
        File(new).writeText("new")
        FilesStore.arrived(new)

        assertEquals("a.txt", FilesStore.replace(context, trash, new, "a.txt").getString("name"))
        assertEquals("new", old.readText())
        val kept = trash.list().single { it.file.name == "a.txt" }
        assertEquals("old", kept.file.readText())
        assertEquals("failed", assertThrows(LinkError::class.java) { FilesStore.replace(context, trash, old.path, "../b.txt") }.code)
        trash.empty(listOf(kept.id))
    }

    @Test
    fun `moving counts a taken name up and refuses a folder into itself`() {
        val a = File(folder, "a").apply { mkdir() }
        val b = File(a, "b").apply { mkdir() }
        File(folder, "x.txt").writeText("new")
        File(a, "x.txt").writeText("old")

        val moved = FilesStore.move(context, listOf(File(folder, "x.txt").path), a.path)
        assertEquals("x (1).txt", moved.getJSONArray("entries").getJSONObject(0).getString("name"))
        assertEquals("old", File(a, "x.txt").readText())
        assertEquals("new", File(a, "x (1).txt").readText())
        assertFalse(File(folder, "x.txt").exists())

        val refused = assertThrows(LinkError::class.java) { FilesStore.move(context, listOf(a.path), b.path) }
        assertEquals("failed", refused.code)
        assertTrue(b.isDirectory)
    }

    @Test
    fun `storage is looked up once a request, however many files it names, and again for the next`() {
        var lookups = 0
        val counting = object : ContextWrapper(context) {
            override fun getSystemService(name: String): Any? {
                if (name == Context.STORAGE_SERVICE) lookups++
                return super.getSystemService(name)
            }
        }
        val paths = (1..5).map { File(folder, "$it.txt").apply { writeText("x") }.path }
        val into = File(folder, "into").apply { mkdir() }

        val moved = FilesStore.move(counting, paths, into.path).getJSONArray("entries")
        assertEquals(5, moved.length())
        assertEquals(1, lookups)

        assertEquals(5, FilesStore.delete(counting, Array(5) { moved.getJSONObject(it).getString("path") }))
        assertEquals(2, lookups)
    }

    @Test
    fun `a path outside storage, or storage itself, refuses the whole batch`() {
        val file = File(folder, "keep.txt").apply { writeText("x") }
        listOf("/data/x", Environment.getExternalStorageDirectory().path).forEach { bad ->
            assertEquals("denied", assertThrows(LinkError::class.java) { FilesStore.delete(context, arrayOf(file.path, bad)) }.code)
        }
        assertTrue(file.exists())
    }
}

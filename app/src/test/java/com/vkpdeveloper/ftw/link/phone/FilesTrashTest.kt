package com.vkpdeveloper.ftw.link.phone

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FilesTrashTest {
    private lateinit var base: File
    private lateinit var root: File
    private lateinit var card: File
    private lateinit var trash: FilesTrash
    private var now = 1_800_000_000_000L

    @Before
    fun setUp() {
        base = Files.createTempDirectory("trash").toFile().canonicalFile
        root = File(base, "emulated/0").apply { mkdirs() }
        card = File(base, "card").apply { mkdirs() }
        trash = FilesTrash(listOf(root, card)) { now }
    }

    @After
    fun tearDown() {
        base.deleteRecursively()
    }

    private fun file(path: String, text: String = path) = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }

    @Test
    fun `a file goes to the Trash and back where it was`() {
        val photo = file("DCIM/a.jpg")
        val item = trash.put(photo)!!
        assertFalse(photo.exists())
        val listed = trash.list().single().json()
        assertEquals(item.id, listed.getString("id"))
        assertEquals("a.jpg", listed.getString("name"))
        assertEquals(photo.path, listed.getString("path"))
        assertEquals(now, listed.getLong("deleted"))

        assertEquals(photo, trash.restore(item.id))
        assertEquals("DCIM/a.jpg", photo.readText())
        assertTrue(trash.list().isEmpty())
    }

    @Test
    fun `a folder goes whole, and its own folder is made again if that is gone`() {
        file("Trips/Goa/1.jpg")
        file("Trips/Goa/more/2.jpg")
        val item = trash.put(File(root, "Trips/Goa"))!!
        File(root, "Trips").deleteRecursively()
        trash.restore(item.id)
        assertEquals("Trips/Goa/more/2.jpg", File(root, "Trips/Goa/more/2.jpg").readText())
    }

    @Test
    fun `what comes back never writes over what took its name`() {
        val first = file("notes.txt", "first")
        val item = trash.put(first)!!
        file("notes.txt", "second")
        assertEquals(File(root, "notes (1).txt"), trash.restore(item.id))
        assertEquals("second", first.readText())
    }

    @Test
    fun `each storage keeps its own, and two of one name stay apart`() {
        val a = trash.put(file("same.txt", "a"))!!
        now += 5
        val onCard = File(card, "same.txt").apply { writeText("b") }
        val b = trash.put(onCard)!!
        assertTrue(b.file.path.startsWith(card.path))
        assertEquals(listOf(b.id, a.id), trash.list().map { it.id })
        assertEquals(onCard, trash.restore(b.id))
        assertEquals("a", trash.restore(a.id)!!.readText())
    }

    @Test
    fun `emptying takes the ones named, or all, and only from the Trash`() {
        val kept = file("keep.txt")
        val a = trash.put(file("a.txt"))!!
        trash.put(file("b.txt"))
        assertEquals(1, trash.empty(listOf(a.id, "../../keep.txt", "123-abc")))
        assertEquals(1, trash.empty())
        assertTrue(trash.list().isEmpty())
        assertTrue(kept.exists())
    }

    @Test
    fun `after 30 days it is gone for good`() {
        trash.put(file("old.txt"))
        now += FilesTrash.KEEP_MS
        val fresh = trash.put(file("new.txt"))!!
        now += 1
        trash.expire()
        assertEquals(listOf(fresh.id), trash.list().map { it.id })
    }

    @Test
    fun `a changed note can't send a file out of shared storage`() {
        val item = trash.put(file("a.txt"))!!
        File(root, "${FilesTrash.FOLDER}/${item.id}/info.json").writeText("""{"path":"${base.path}/elsewhere/a.txt","deleted":1}""")
        assertNull(trash.restore(item.id))
        assertFalse(File(base, "elsewhere").exists())
        assertNotNull(trash.list().singleOrNull())
    }

    @Test
    fun `a changed note can't put a file back into the Trash itself`() {
        val item = trash.put(file("a.txt"))!!
        val slot = File(root, "${FilesTrash.FOLDER}/${item.id}")
        File(slot, "info.json").writeText("""{"path":"${slot.path}/back.txt","deleted":1}""")
        assertNull(trash.restore(item.id))
        assertEquals("a.txt", item.file.readText())
    }

    @Test
    fun `emptying leaves what it did not put there`() {
        trash.put(file("a.txt"))
        val other = file("${FilesTrash.FOLDER}/2026-12/mine.txt")
        assertEquals(1, trash.empty())
        assertTrue(other.exists())
    }

    @Test
    fun `the Trash knows what is in it`() {
        val item = trash.put(file("a.txt"))!!
        assertTrue(trash.holds(item.file))
        assertTrue(trash.holds(File(root, FilesTrash.FOLDER)))
        assertFalse(trash.holds(File(root, "a.txt")))
    }
}

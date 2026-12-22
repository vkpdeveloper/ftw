package com.vkpdeveloper.ftw.link.phone

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.concurrent.thread

class FileMovesTest {
    private lateinit var base: File

    @Before
    fun setUp() {
        base = Files.createTempDirectory("moves").toFile().canonicalFile
    }

    @After
    fun tearDown() {
        base.deleteRecursively()
    }

    private fun file(path: String) = File(base, path).apply { parentFile!!.mkdirs(); writeText(path) }

    @Test
    fun `a folder holds itself and what is inside it, not one that shares its start`() {
        assertTrue(FileMoves.holds(File("/s/Trips"), File("/s/Trips")))
        assertTrue(FileMoves.holds(File("/s/Trips"), File("/s/Trips/Goa")))
        assertFalse(FileMoves.holds(File("/s/Trips"), File("/s/Trips 2")))
    }

    @Test
    fun `both ways move a folder whole`() {
        listOf(false, true).forEach { copy ->
            file("from$copy/a/b.txt").setLastModified(1_700_000_000_000)
            val dir = File(base, "to").apply { mkdirs() }
            val to = FileMoves.move(File(base, "from$copy"), dir, copy)!!
            assertEquals(File(dir, "from$copy"), to)
            assertFalse(File(base, "from$copy").exists())
            assertEquals("from$copy/a/b.txt", File(to, "a/b.txt").readText())
            assertEquals(1_700_000_000_000, File(to, "a/b.txt").lastModified())
        }
    }

    @Test
    fun `a name that is taken is never written over`() {
        val taken = file("to/a.txt")
        assertEquals("a (1).txt", FileMoves.move(file("one/a.txt"), taken.parentFile!!, copy = false)?.name)
        assertEquals("a (2).txt", FileMoves.move(file("two/a.txt"), taken.parentFile!!, copy = true)?.name)
        assertEquals("to/a.txt", taken.readText())
        assertEquals("one/a.txt", File(base, "to/a (1).txt").readText())
        assertEquals("two/a.txt", File(base, "to/a (2).txt").readText())
    }

    @Test
    fun `many at once each get a name of their own`() {
        val dir = File(base, "to").apply { mkdirs() }
        val from = (0 until 24).map { file("$it/same.txt") }
        val threads = from.mapIndexed { i, f -> thread { FileMoves.move(f, dir, copy = i % 2 == 0) } }
        threads.forEach { it.join() }
        assertEquals(from.indices.map { "$it/same.txt" }.toSet(), dir.listFiles()!!.map { it.readText() }.toSet())
    }

    @Test
    fun `a copy that fails leaves the original and nothing half done`() {
        val from = file("from/a.txt")
        val dir = File(base, "missing")
        assertNull(FileMoves.move(from.parentFile!!, dir, copy = true))
        assertTrue(from.exists())
        assertFalse(dir.exists())
    }
}

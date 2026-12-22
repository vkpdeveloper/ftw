package com.vkpdeveloper.ftw.link.phone

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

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
            val to = File(base, "to$copy")
            assertTrue(FileMoves.move(File(base, "from$copy"), to, copy))
            assertFalse(File(base, "from$copy").exists())
            assertEquals("from$copy/a/b.txt", File(to, "a/b.txt").readText())
            assertEquals(1_700_000_000_000, File(to, "a/b.txt").lastModified())
        }
    }

    @Test
    fun `a name that is taken is never written over`() {
        val from = file("a.txt")
        val taken = file("b.txt")
        assertFalse(FileMoves.move(from, taken, copy = false))
        assertFalse(FileMoves.move(from, taken, copy = true))
        assertEquals("b.txt", taken.readText())
        assertTrue(from.exists())
    }

    @Test
    fun `a copy that fails leaves the original and nothing half done`() {
        val from = file("from/a.txt")
        val to = File(base, "missing/deep")
        assertFalse(FileMoves.move(from.parentFile!!, to, copy = true))
        assertTrue(from.exists())
        assertFalse(to.exists())
    }
}

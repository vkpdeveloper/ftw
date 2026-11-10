package com.vkpdeveloper.ftw.link.files

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SafePathsTest {
    private lateinit var base: File
    private lateinit var root: File
    private lateinit var outside: File

    @Before
    fun setUp() {
        base = Files.createTempDirectory("safepaths").toFile().canonicalFile
        root = File(base, "storage/emulated/0").apply { mkdirs() }
        File(root, "Download").mkdirs()
        outside = File(base, "data/secret").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        base.deleteRecursively()
    }

    private fun resolve(path: String) = SafePaths.resolve(listOf(root), path)

    @Test
    fun allowsTheRootAndAnythingUnderIt() {
        assertEquals(root, resolve(root.path))
        assertEquals(File(root, "Download"), resolve("${root.path}/Download"))
        assertEquals(File(root, "Download/new.txt"), resolve("${root.path}/Download/new.txt"))
    }

    @Test
    fun refusesDotDotOutOfTheRoot() {
        assertNull(resolve("${root.path}/../../../data/secret"))
        assertNull(resolve("${root.path}/Download/../../0/../../../data"))
        assertNull(resolve("${root.path}/.."))
        assertEquals(File(root, "Download"), resolve("${root.path}/Download/./../Download"))
    }

    @Test
    fun refusesPathsElsewhere() {
        assertNull(resolve(outside.path))
        assertNull(resolve("/data/data/com.vkpdeveloper.ftw"))
        assertNull(resolve("Download"))
        assertNull(resolve(""))
        assertNull(resolve("${root.path}/Download\u0000/x"))
    }

    @Test
    fun refusesASiblingThatSharesThePrefix() {
        val sibling = File(base, "storage/emulated/0evil").apply { mkdirs() }
        assertNull(resolve(sibling.path))
    }

    @Test
    fun refusesSymlinksThatLeadOutside() {
        val link = File(root, "Download/escape")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        assertNull(resolve(link.path))
        assertNull(resolve("${link.path}/anything"))
    }

    @Test
    fun knowsTheRootItself() {
        assertTrue(SafePaths.isRoot(listOf(root), resolve("${root.path}/Download/..")!!))
        assertFalse(SafePaths.isRoot(listOf(root), resolve("${root.path}/Download")!!))
    }

    @Test
    fun namesStayPlain() {
        assertEquals("notes.txt", SafePaths.name("  notes.txt "))
        assertNull(SafePaths.name("../notes.txt"))
        assertNull(SafePaths.name("a/b"))
        assertNull(SafePaths.name(".."))
        assertNull(SafePaths.name("."))
        assertNull(SafePaths.name(""))
        assertNull(SafePaths.name("x".repeat(256)))
    }

    @Test
    fun freeNameCountsUp() {
        val taken = setOf("photo.jpg", "photo (1).jpg", "notes")
        assertEquals("photo (2).jpg", SafePaths.freeName("photo.jpg") { it in taken })
        assertEquals("notes (1)", SafePaths.freeName("notes") { it in taken })
        assertEquals(".nomedia (1)", SafePaths.freeName(".nomedia") { it == ".nomedia" })
        assertEquals("new.txt", SafePaths.freeName("new.txt") { it in taken })
    }
}

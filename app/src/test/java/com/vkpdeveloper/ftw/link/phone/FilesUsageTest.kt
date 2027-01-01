package com.vkpdeveloper.ftw.link.phone

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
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
class FilesUsageTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("usage").toFile().canonicalFile
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun file(path: String, bytes: Int) = File(root, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes)) }

    @Test
    fun `folders add up everything inside, biggest first, with the Trash on its own`() {
        file("Movies/a.mp4", 500)
        file("Movies/old/b.mp4", 300)
        file("Download/c.zip", 600)
        file("note.txt", 10)
        file(".trash/x", 9_000)
        val usage = FilesUsage.of(root, { it.name == ".trash" })
        assertEquals(listOf("Movies" to 800L, "Download" to 600L, "note.txt" to 10L), usage.items.map { it.file.name to it.size })
        assertEquals(listOf(2, 1, 1), usage.items.map { it.files })
        assertEquals(listOf("c.zip", "a.mp4", "b.mp4", "note.txt"), usage.biggest.map { it.file.name })
        assertEquals(1_410L, usage.total)
        assertEquals(9_000L, usage.trash)
        assertTrue(!usage.partial)
    }

    @Test
    fun `direct children keep the largest 100 in stable order and retain the full total`() {
        repeat(150) { file("item-$it", it % 17 + 1) }
        val expected = root.listFiles()!!.map { it.name to it.length() }.sortedByDescending { it.second }.take(100)
        val usage = FilesUsage.of(root, { false })
        assertEquals((0 until 150).sumOf { (it % 17 + 1).toLong() }, usage.total)
        assertEquals(expected, usage.items.map { it.file.name to it.size })
        assertEquals(100, usage.items.size)
    }

    @Test
    fun `ranking matches stable sort at the 100 item boundary`() {
        val candidates = (0 until 300).map { FilesUsage.Sized(File("item-$it"), (it * 31L) % 7, 1) }
        val ranking = FilesUsage.ItemRanking(100)
        candidates.forEach(ranking::add)
        assertEquals(candidates.sortedByDescending { it.size }.take(100), ranking.sorted())
    }

    @Test
    fun `empty folders count against the time limit too`() {
        repeat(20) { File(root, "d/$it").mkdirs() }
        var tick = 0L
        assertTrue(FilesUsage.of(root, { false }, limitMs = 5, clock = { tick.also { tick += 1_000_000 } }).partial)
    }

    @Test
    fun `it stops at its time limit and says so`() {
        repeat(20) { file("d/$it", 1) }
        var tick = 0L
        val usage = FilesUsage.of(root, { false }, limitMs = 5, clock = { tick.also { tick += 1_000_000 } })
        assertTrue(usage.partial)
        assertTrue(usage.total < 20)
    }
}

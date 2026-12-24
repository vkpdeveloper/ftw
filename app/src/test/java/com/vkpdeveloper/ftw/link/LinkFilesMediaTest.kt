package com.vkpdeveloper.ftw.link

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkFilesMediaTest {
    private fun media(id: String, added: Long) = LinkFiles.Media(added, JSONObject().put("id", id))

    @Test
    fun `photos and videos interleave newest first and stop at the limit`() {
        val photos = listOf(media("3", 300), media("1", 100))
        val videos = listOf(media("video:4", 400), media("video:2", 200))

        val merged = LinkFiles.newestFirst(photos, videos, limit = 3)

        assertEquals(listOf("video:4", "3", "video:2"), merged.map { it.json.getString("id") })
    }

    @Test
    fun `recent media merge keeps photo-first ties and matches stable sorting`() {
        val photos = listOf(media("a", 500), media("b", 300), media("c", 300), media("d", 100))
        val videos = listOf(media("v1", 500), media("v2", 300), media("v3", 200))
        for (count in 0..8) {
            val expected = (photos + videos).sortedByDescending { it.added }.take(count)
            assertEquals(expected, LinkFiles.newestFirst(photos, videos, count))
            assertEquals(photos.take(count), LinkFiles.newestFirst(photos, emptyList(), count))
            assertEquals(videos.take(count), LinkFiles.newestFirst(emptyList(), videos, count))
        }
    }

    @Test
    fun `a ranged get is clamped to the file and a plain one sends it whole`() {
        assertNull(LinkFiles.byteRange(offset = 0, length = null, size = 1000))
        assertEquals(0L..99L, LinkFiles.byteRange(offset = 0, length = 100, size = 1000))
        assertEquals(900L..999L, LinkFiles.byteRange(offset = 900, length = 500, size = 1000))
        assertEquals(500L..999L, LinkFiles.byteRange(offset = 500, length = null, size = 1000))
        assertEquals(1L..999L, LinkFiles.byteRange(offset = 1, length = Long.MAX_VALUE, size = 1000))
        val past = runCatching { LinkFiles.byteRange(offset = 1000, length = 10, size = 1000) }.exceptionOrNull()
        assertEquals("failed", (past as LinkError).code)
    }

    @Test
    fun `range stream sends only the asked bytes, from a file or any stream`() {
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        val file = File.createTempFile("range", ".bin").apply {
            writeBytes(bytes)
            deleteOnExit()
        }
        val fromFile = LinkFiles.RangeInputStream(FileInputStream(file), 150_000, 30_000).use { it.readBytes() }
        assertArrayEquals(bytes.copyOfRange(150_000, 180_000), fromFile)

        val fromStream = LinkFiles.RangeInputStream(ByteArrayInputStream(bytes), 199_990, 100).use { it.readBytes() }
        assertArrayEquals(bytes.copyOfRange(199_990, 200_000), fromStream)
    }
}

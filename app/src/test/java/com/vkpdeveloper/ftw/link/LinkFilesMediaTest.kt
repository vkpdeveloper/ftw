package com.vkpdeveloper.ftw.link

import android.app.Application
import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun `owned thumbnail encoding releases its bitmap but shared artwork stays usable`() {
        val oldThumbnails = List(8) { Bitmap.createBitmap(1024, 768, Bitmap.Config.ARGB_8888) }
        try {
            oldThumbnails.forEach { LinkMedia.encodeJpeg(it, 256) }
            assertEquals(25_165_824, oldThumbnails.filterNot { it.isRecycled }.sumOf { it.byteCount })
        } finally {
            oldThumbnails.forEach { it.recycle() }
        }

        val thumbnails = List(8) { Bitmap.createBitmap(1024, 768, Bitmap.Config.ARGB_8888) }
        val jpeg = Base64.decode(LinkMedia.encodeOwnedJpeg(thumbnails.first(), 256), Base64.NO_WRAP)
        thumbnails.drop(1).forEach { LinkMedia.encodeOwnedJpeg(it, 256) }
        assertEquals(0, thumbnails.filterNot { it.isRecycled }.sumOf { it.byteCount })
        assertTrue(thumbnails.all { it.isRecycled })
        assertEquals(0xff, jpeg[0].toInt() and 0xff)
        assertEquals(0xd8, jpeg[1].toInt() and 0xff)

        val unscaled = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        LinkMedia.encodeOwnedJpeg(unscaled, 256)
        assertTrue(unscaled.isRecycled)

        val artwork = Bitmap.createBitmap(1024, 768, Bitmap.Config.ARGB_8888)
        try {
            LinkMedia.encodeJpeg(artwork, 256)
            assertFalse(artwork.isRecycled)
        } finally {
            artwork.recycle()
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

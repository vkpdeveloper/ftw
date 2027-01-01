package com.vkpdeveloper.ftw.link

import android.app.Application
import android.graphics.Bitmap
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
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
    fun `MMS compression releases input and scaled bitmaps and keeps JPEG bytes`() {
        val previousInput = Bitmap.createBitmap(2000, 1500, Bitmap.Config.ARGB_8888)
        val previousScaled = Bitmap.createScaledBitmap(previousInput, 1600, 1200, true)
        val previousJpeg = ByteArrayOutputStream()
        try {
            previousScaled.compress(Bitmap.CompressFormat.JPEG, 85, previousJpeg)
            assertEquals(19_680_000, previousInput.byteCount + previousScaled.byteCount)
        } finally {
            previousScaled.recycle()
            previousInput.recycle()
        }

        val input = Bitmap.createBitmap(2000, 1500, Bitmap.Config.ARGB_8888)
        val scaledBitmaps = mutableListOf<Bitmap>()
        val prepared = LinkMms.shrinkBitmap(input, 1_000_000, "sample.png") { source, side ->
            Bitmap.createScaledBitmap(source, side, side * source.height / source.width, true)
                .also(scaledBitmaps::add)
        }
        assertTrue(input.isRecycled)
        assertEquals(1, scaledBitmaps.size)
        assertTrue(scaledBitmaps.all(Bitmap::isRecycled))
        assertEquals(0, (listOf(input) + scaledBitmaps).filterNot(Bitmap::isRecycled).sumOf(Bitmap::getByteCount))
        assertEquals("sample.jpg", prepared.name)
        assertArrayEquals(previousJpeg.toByteArray(), prepared.bytes)

        val tooSmall = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val error = runCatching { LinkMms.shrinkBitmap(tooSmall, 1, "small.png") }.exceptionOrNull()
        assertEquals("failed", (error as LinkError).code)
        assertTrue(tooSmall.isRecycled)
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

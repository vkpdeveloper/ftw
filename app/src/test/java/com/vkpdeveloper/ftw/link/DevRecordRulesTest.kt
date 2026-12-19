package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale

class DevRecordRulesTest {
    @Test
    fun `the long side is capped at 720 and both sides stay even`() {
        assertEquals(324 to 720, DevRecordRules.size(1080, 2400))
        assertEquals(720 to 324, DevRecordRules.size(2400, 1080))
        // A tall odd screen rounds to even.
        val (w, h) = DevRecordRules.size(1081, 2401)
        assertEquals(0, w % 2)
        assertEquals(0, h % 2)
        assertEquals(720, h)
    }

    @Test
    fun `a small screen is never scaled up`() {
        assertEquals(480 to 640, DevRecordRules.size(480, 640))
        assertEquals(324 to 720, DevRecordRules.size(0, 0))
    }

    @Test
    fun `file names carry the app and when it started, made safe`() {
        val at = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 19, 14, 5, 32) }.timeInMillis
        assertEquals("Todo-2026-12-19_14-05-32.mp4", DevRecordRules.fileName("Todo", at, Locale.US))
        assertEquals("My_App_ Beta-2026-12-19_14-05-32.mp4", DevRecordRules.fileName("My/App: Beta", at, Locale.US))
        assertEquals("Recording-2026-12-19_14-05-32.mp4", DevRecordRules.fileName("  ", at, Locale.US))
    }

    @Test
    fun `the last 20 are kept, oldest go first`() {
        val items = (1..23).map { DevRecordRules.Item("id$it", "r$it.mp4", 1, it * 1000L) }.shuffled()
        val gone = DevRecordRules.toDelete(items).map { it.id }.toSet()
        assertEquals(setOf("id1", "id2", "id3"), gone)
        assertTrue(DevRecordRules.toDelete(items.take(20)).isEmpty())
        assertEquals("id23", DevRecordRules.newestFirst(items).first().id)
    }

    @Test
    fun `the share dialog is pressed only for a mirror, never while a recording asks or runs`() {
        assertTrue(DevRecordRules.mayAutoPress(mirrorWaiting = true, recordingBusy = false))
        assertFalse(DevRecordRules.mayAutoPress(mirrorWaiting = true, recordingBusy = true))
        assertFalse(DevRecordRules.mayAutoPress(mirrorWaiting = false, recordingBusy = true))
        assertFalse(DevRecordRules.mayAutoPress(mirrorWaiting = false, recordingBusy = false))
    }

    @Test
    fun `a recording waits for the mirror and for room`() {
        assertEquals(DevRecordRules.MIRROR_BUSY, DevRecordRules.cantStart(mirrorBusy = true, recording = false, freeBytes = Long.MAX_VALUE))
        assertEquals(DevRecordRules.NO_ROOM, DevRecordRules.cantStart(mirrorBusy = false, recording = false, freeBytes = 10L * 1024 * 1024))
        assertNull(DevRecordRules.cantStart(mirrorBusy = false, recording = false, freeBytes = 5L * 1024 * 1024 * 1024))
        // Free space that can't be read doesn't stop it.
        assertNull(DevRecordRules.cantStart(mirrorBusy = false, recording = false, freeBytes = -1))
    }

    @Test
    fun `a video goes to the computer only when its folder is known and is not Movies-CalmOS`() {
        // Test recordings, by either column, are refused.
        assertFalse(DevRecordRules.mayShareVideo("Movies/CalmOS/", null))
        assertFalse(DevRecordRules.mayShareVideo("movies/calmos", "/storage/emulated/0/DCIM/Camera/a.mp4"))
        assertFalse(DevRecordRules.mayShareVideo(null, "/storage/emulated/0/Movies/CalmOS/Todo.mp4"))
        assertFalse(DevRecordRules.mayShareVideo("DCIM/Camera/", "/storage/emulated/0/Movies/CalmOS/Todo.mp4"))
        assertFalse(DevRecordRules.mayShareVideo(null, "/storage/emulated/0/Android/data/x/files/Movies/CalmOS/Todo.mp4"))
        // A folder that can't be read is refused too.
        assertFalse(DevRecordRules.mayShareVideo(null, null))
        assertFalse(DevRecordRules.mayShareVideo("  ", ""))
        // Everyday videos go.
        assertTrue(DevRecordRules.mayShareVideo("DCIM/Camera/", null))
        assertTrue(DevRecordRules.mayShareVideo("Movies/", "/storage/emulated/0/Movies/clip.mp4"))
        assertTrue(DevRecordRules.mayShareVideo(null, "/storage/emulated/0/Movies/CalmOS Trip/clip.mp4"))
        assertTrue(DevRecordRules.mayShareVideo("Movies/CalmOSX/", null))
    }

    @Test
    fun `durations and sizes read plainly`() {
        assertEquals("0:05", DevRecordRules.duration(5_400))
        assertEquals("10:00", DevRecordRules.duration(DevRecordRules.MAX_MS))
        assertEquals("1:02:03", DevRecordRules.duration(3_723_000))
        assertEquals("820 KB", DevRecordRules.bytes(820L * 1024))
        assertEquals("12.4 MB", DevRecordRules.bytes((12.4 * 1024 * 1024).toLong()))
        assertTrue(DevRecordRules.savedText("Todo", 42_000, 3L * 1024 * 1024).startsWith("Todo, 0:42, 3.0 MB."))
    }
}

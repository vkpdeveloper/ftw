package com.vkpdeveloper.ftw.chatgpt.attachments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraRowTest {

    @Test
    fun `first tap explains until both are on`() {
        assertTrue(CameraRow.layout(asked = false, camera = false, photos = PhotoAccess.NONE).explainer)
        assertTrue(CameraRow.layout(asked = false, camera = true, photos = PhotoAccess.PARTIAL).explainer)
        assertFalse(CameraRow.layout(asked = false, camera = true, photos = PhotoAccess.FULL).explainer)
    }

    @Test
    fun `never asks again once answered`() {
        PhotoAccess.entries.forEach { photos ->
            assertFalse(CameraRow.layout(asked = true, camera = false, photos = photos).explainer)
        }
    }

    @Test
    fun `both on shows the live camera and latest photos`() {
        val layout = CameraRow.layout(asked = true, camera = true, photos = PhotoAccess.FULL)
        assertEquals(CameraRowLayout(explainer = false, liveCamera = true, recentPhotos = true, photosTile = false), layout)
    }

    @Test
    fun `both off shows the Camera and Photos tiles`() {
        val layout = CameraRow.layout(asked = true, camera = false, photos = PhotoAccess.NONE)
        assertEquals(CameraRowLayout(explainer = false, liveCamera = false, recentPhotos = false, photosTile = true), layout)
    }

    @Test
    fun `partial photo access shows the allowed photos and keeps the Photos tile`() {
        val layout = CameraRow.layout(asked = true, camera = true, photos = PhotoAccess.PARTIAL)
        assertTrue(layout.liveCamera)
        assertTrue(layout.recentPhotos)
        assertTrue(layout.photosTile)
    }

    @Test
    fun `picks keep tap order and a second tap unpicks`() {
        var picked = emptyList<String>()
        picked = CameraRow.toggle(picked, "a", room = 10)!!
        picked = CameraRow.toggle(picked, "c", room = 10)!!
        picked = CameraRow.toggle(picked, "b", room = 10)!!
        assertEquals(listOf("a", "c", "b"), picked)
        picked = CameraRow.toggle(picked, "c", room = 10)!!
        assertEquals(listOf("a", "b"), picked)
    }

    @Test
    fun `no new pick past the room left, but unpicking still works`() {
        val full = listOf("a", "b")
        assertNull(CameraRow.toggle(full, "c", room = 2))
        assertEquals(listOf("b"), CameraRow.toggle(full, "a", room = 2))
        assertNull(CameraRow.toggle(emptyList(), "a", room = 0))
    }

    @Test
    fun `add label counts photos`() {
        assertEquals("Add 1 photo", CameraRow.addLabel(1))
        assertEquals("Add 2 photos", CameraRow.addLabel(2))
    }
}

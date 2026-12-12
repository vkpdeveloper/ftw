package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkRichNotificationsTest {
    @Test
    fun `picture ids carry the post they came from`() {
        val id = LinkRichNotifications.imageId(1_733_900_000_123, "m4.a")
        assertEquals("1733900000123.m4.a", id)
        assertEquals(1_733_900_000_123L to "m4.a", LinkRichNotifications.parseImageId(id))
        assertEquals(5L to "picture", LinkRichNotifications.parseImageId("5.picture"))
        assertEquals(5L to "avatar", LinkRichNotifications.parseImageId("5.avatar"))
        assertEquals(5L to "m12.p", LinkRichNotifications.parseImageId("5.m12.p"))
    }

    @Test
    fun `ids a computer made up are refused`() {
        for (id in listOf("", "picture", "x.picture", "5.", "5.icon", "5.m.a", "5.m1.z", "5.m1.a/../b", "5.m12345.a")) {
            assertNull(id, LinkRichNotifications.parseImageId(id))
        }
    }

    @Test
    fun `sender photos keep their id across re-posts`() {
        val id = LinkRichNotifications.senderPhotoId("person-1\n")
        assertEquals(id, LinkRichNotifications.senderPhotoId("person-1\n"))
        assertTrue(id, Regex("s[0-9a-f]{16}\\.a").matches(id))
        assertTrue(LinkRichNotifications.isSenderPhotoId(id))
        assertNotEquals(id, LinkRichNotifications.senderPhotoId("person-2\n"))
        assertNotEquals(id, LinkRichNotifications.senderPhotoId("person-1\ncontent://app/photo/2"))
        assertNull(LinkRichNotifications.parseImageId(id))
    }

    @Test
    fun `sender photo ids a computer made up are refused`() {
        for (id in listOf("", "s.a", "s0123.a", "S0123456789abcdef.a", "s0123456789ABCDEF.a", "s0123456789abcdef.p", "s0123456789abcdef0.a", "5.m1.a")) {
            assertFalse(id, LinkRichNotifications.isSenderPhotoId(id))
        }
    }

    @Test
    fun `buttons are named for what they do`() {
        assertEquals("reply", LinkRichNotifications.semanticName(1))
        assertEquals("mark_read", LinkRichNotifications.semanticName(2))
        assertEquals("archive", LinkRichNotifications.semanticName(5))
        assertEquals("call", LinkRichNotifications.semanticName(10))
        assertNull(LinkRichNotifications.semanticName(0))
        assertNull(LinkRichNotifications.semanticName(99))
    }

    @Test
    fun `the new requests are routed`() {
        assertTrue("notif.open" in LinkRichNotifications.REQUESTS)
        assertTrue("notif.image" in LinkRichNotifications.REQUESTS)
    }
}

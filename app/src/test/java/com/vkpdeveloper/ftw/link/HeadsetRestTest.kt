package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadsetRestTest {
    private val rest = HeadsetRest()
    private val silence = ByteArray(3_840)
    private val sound = ByteArray(3_840).also { it[it.lastIndex] = 1 }

    private fun plays(chunk: ByteArray, now: Long) = rest.plays(chunk, 0, chunk.size, now)

    @Test
    fun `silence plays for two seconds, then is skipped until the first sound`() {
        assertTrue(plays(sound, now = 1_000))
        assertTrue(plays(silence, now = 1_020))
        assertEquals(1L, rest.check(now = 2_999))
        assertTrue(plays(silence, now = 2_999))

        assertEquals(0L, rest.check(now = 3_000))
        assertTrue(rest.resting)
        assertFalse(plays(silence, now = 3_020))

        assertTrue(plays(sound, now = 9_000))
        assertFalse(rest.resting)
        assertTrue(plays(silence, now = 9_020))
    }

    @Test
    fun `rests when chunks stop coming`() {
        plays(sound, now = 1_000)
        assertEquals(0L, rest.check(now = 60_000))
        assertTrue(rest.resting)
    }

    @Test
    fun `sound within the two seconds puts the rest off`() {
        plays(sound, now = 1_000)
        plays(sound, now = 2_500)
        assertEquals(1_500L, rest.check(now = 3_000))
        assertFalse(rest.resting)
    }

    @Test
    fun `silence before any sound is skipped`() {
        assertFalse(plays(silence, now = 1_000))
        assertTrue(rest.resting)
    }

    @Test
    fun `only the chunk's own bytes count`() {
        val bytes = byteArrayOf(1, 0, 0, 0, 0, 1)
        assertFalse(rest.plays(bytes, 1, 4, now = 1_000))
        assertTrue(rest.plays(bytes, 1, 5, now = 1_000))
    }
}

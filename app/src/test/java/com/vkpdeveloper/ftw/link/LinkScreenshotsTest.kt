package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.LinkScreenshots.Shot
import org.junit.Assert.assertEquals
import org.junit.Test

class LinkScreenshotsTest {
    private val first = Shot(10, 100)
    private val second = Shot(11, 100)

    private fun due(vararg fresh: Shot, sent: MutableSet<Long> = mutableSetOf(), unsharedUntil: Long = 0) =
        LinkScreenshots.due(fresh.toList(), sent, unsharedUntil)

    @Test
    fun `two screenshots in one second both go, the newest last`() {
        assertEquals(listOf(first, second), due(second, first))
    }

    @Test
    fun `a screenshot goes once, also after a newer one is deleted`() {
        assertEquals(emptyList<Shot>(), due(second, first, sent = mutableSetOf(10, 11)))
        assertEquals(emptyList<Shot>(), due(first, sent = mutableSetOf(10, 11)))
    }

    @Test
    fun `a screenshot that was pending while a later one went still goes`() {
        assertEquals(listOf(second), due(second))
        assertEquals(listOf(first), due(second, first, sent = mutableSetOf(11)))
    }

    @Test
    fun `one taken while nobody was sharing does not go along with the next`() {
        val next = Shot(12, 105)
        assertEquals(listOf(next), due(next, first, unsharedUntil = 100))
        assertEquals(emptyList<Shot>(), due(next, first, sent = mutableSetOf(12), unsharedUntil = 100))
    }

    @Test
    fun `of many at once the three newest go and the rest never do`() {
        val restored = (69L downTo 20L).map { Shot(it, 100) }
        val sent = mutableSetOf<Long>()
        val going = LinkScreenshots.due(restored, sent, unsharedUntil = 0)
        assertEquals(listOf(67L, 68L, 69L), going.map { it.id })
        // Not readable yet, so the same three are tried again and no others take their place.
        assertEquals(going, LinkScreenshots.due(restored, sent, unsharedUntil = 0))
        going.mapTo(sent) { it.id }
        assertEquals(emptyList<Shot>(), LinkScreenshots.due(restored, sent, unsharedUntil = 0))
        assertEquals(emptyList<Shot>(), LinkScreenshots.due(restored.drop(3), sent, unsharedUntil = 0))
    }
}

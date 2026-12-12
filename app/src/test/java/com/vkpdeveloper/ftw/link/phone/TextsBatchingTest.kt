package com.vkpdeveloper.ftw.link.phone

import com.vkpdeveloper.ftw.link.LinkMms
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextsBatchingTest {
    private fun part(id: Long, mime: String = "image/jpeg") = MmsStore.Part(id, mime, null, null, hasData = true)

    @Test
    fun partsFromOneQueryGroupByMessageInStoreOrder() {
        val grouped = groupParts(listOf(7L to part(1, "application/smil"), 9L to part(2), 7L to part(3, "text/plain"), 7L to part(4)))

        assertEquals(setOf(7L, 9L), grouped.keys)
        assertEquals(listOf(1L, 3L, 4L), grouped.getValue(7L).map { it.id })
        assertEquals(listOf(2L), grouped.getValue(9L).map { it.id })
        assertNull(grouped[8L])
    }

    @Test
    fun partBatchesStayUnderSqliteArgumentLimit() {
        val chunks = (1L..450L).toList().chunked(PART_BATCH)
        assertEquals(listOf(200, 200, 50), chunks.map { it.size })
    }

    @Test
    fun callLogSelectionTakesBeforeAfterOrBoth() {
        assertEquals(null to null, CallsStore.selection(0, 0).let { it.first to it.second?.toList() })
        CallsStore.selection(500, 0).let { (where, args) ->
            assertEquals("date < ?", where)
            assertArrayEquals(arrayOf("500"), args)
        }
        CallsStore.selection(0, 300).let { (where, args) ->
            assertEquals("date >= ?", where)
            assertArrayEquals(arrayOf("300"), args)
        }
        CallsStore.selection(500, 300).let { (where, args) ->
            assertEquals("date < ? AND date >= ?", where)
            assertArrayEquals(arrayOf("500", "300"), args)
        }
    }

    @Test
    fun thumbnailsSampleDownToTheTargetSide() {
        assertEquals(1, LinkMms.sampleSize(300, 200, 400))
        assertEquals(1, LinkMms.sampleSize(799, 600, 400))
        assertEquals(2, LinkMms.sampleSize(800, 600, 400))
        assertEquals(8, LinkMms.sampleSize(4000, 3000, 400))
        assertEquals(8, LinkMms.sampleSize(3000, 4000, 400))
        assertEquals(1, LinkMms.sampleSize(0, 0, 400))
    }
}

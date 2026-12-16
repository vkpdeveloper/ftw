package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgentBasesTest {
    private data class Read(val snap: Int, val tag: String = "")

    @Test
    fun findsAnEarlierBatchStartAfterOtherReads() {
        val bases = ArrayDeque<Read>()
        AgentBases.keep(bases, Read(7), Read::snap)
        assertEquals(Read(7), AgentBases.find(bases, 7, Read::snap))
        assertNull(AgentBases.find(bases, 8, Read::snap))
    }

    @Test
    fun keepsOnePerSnapAndOnlyTheNewest() {
        val bases = ArrayDeque<Read>()
        AgentBases.keep(bases, Read(1, "a"), Read::snap)
        AgentBases.keep(bases, Read(1, "b"), Read::snap)
        assertEquals(1, bases.size)
        assertEquals("b", AgentBases.find(bases, 1, Read::snap)!!.tag)
        for (snap in 2..10) AgentBases.keep(bases, Read(snap), Read::snap)
        assertEquals(AgentBases.CAP, bases.size)
        assertNull(AgentBases.find(bases, 6, Read::snap))
        assertEquals(Read(10), AgentBases.find(bases, 10, Read::snap))
    }
}

package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgentBasesTest {
    private data class Read(val snap: Int, val tag: String = "")

    @Test
    fun findsAnEarlierBatchStartAfterOtherReads() {
        val bases = ArrayDeque<Read>()
        AgentBases.keep(bases, Read(7), snap = Read::snap)
        assertEquals(Read(7), AgentBases.find(bases, 7, Read::snap))
        assertNull(AgentBases.find(bases, 8, Read::snap))
    }

    @Test
    fun keepsOnePerSnapAndOnlyTheNewest() {
        val bases = ArrayDeque<Read>()
        AgentBases.keep(bases, Read(1, "a"), snap = Read::snap)
        AgentBases.keep(bases, Read(1, "b"), snap = Read::snap)
        assertEquals(1, bases.size)
        assertEquals("b", AgentBases.find(bases, 1, Read::snap)!!.tag)
        for (snap in 2..10) AgentBases.keep(bases, Read(snap), snap = Read::snap)
        assertEquals(AgentBases.CAP, bases.size)
        assertNull(AgentBases.find(bases, 6, Read::snap))
        assertEquals(Read(10), AgentBases.find(bases, 10, Read::snap))
    }

    @Test
    fun keepsTheReadTheStepsNameThroughManySplits() {
        val bases = ArrayDeque<Read>()
        val planned = setOf(1)
        AgentBases.keep(bases, Read(1), planned, Read::snap)
        // Five fresh Calculator opens in one do_steps: five more batch starts, each told (keep) that a later step names read 1.
        for (snap in 2..6) AgentBases.keep(bases, Read(snap), planned, Read::snap)
        assertEquals(AgentBases.CAP, bases.size)
        assertEquals(Read(1), AgentBases.find(bases, 1, Read::snap))
        assertEquals(Read(6), AgentBases.find(bases, 6, Read::snap))
        assertNull(AgentBases.find(bases, 2, Read::snap))
    }

    @Test
    fun namesTheSnapsOfStepsThatHaveOne() {
        val steps = listOf<Int?>(3, null, 3, 5)
        assertEquals(setOf(3, 5), AgentBases.named(steps) { it })
    }
}

package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which motions a pointer test plays, and where, worked out without a screen. */
class AgentPointerTestRulesTest {

    @Test
    fun `all plays every motion once, in order`() {
        val picked = AgentPointerTestRules.pick(listOf("all", "tap"))
        assertEquals(AgentPointerTestRules.MOTIONS, picked.motions)
        assertTrue(picked.unknown.isEmpty())
        assertEquals(AgentPointerTestRules.MOTIONS.size, AgentPointerTestRules.MOTIONS.toSet().size)
    }

    @Test
    fun `names are taken however they are written, and other words for them too`() {
        val picked = AgentPointerTestRules.pick(listOf("Long press", "zig-zag", "COPY", "pinch", "edge arrow", "colour", "Pinch"))
        assertEquals(listOf("long_press", "zigzag", "carry", "pinch", "scroll", "colors"), picked.motions)
        assertTrue(picked.unknown.isEmpty())
    }

    @Test
    fun `unknown names are kept to say so, and blanks are skipped`() {
        val picked = AgentPointerTestRules.pick(listOf("tap", " ", "moonwalk"))
        assertEquals(listOf("tap"), picked.motions)
        assertEquals(listOf("moonwalk"), picked.unknown)
    }

    @Test
    fun `no other word stands for something that is not a motion`() {
        for (name in AgentPointerTestRules.MOTIONS) assertEquals(listOf(name), AgentPointerTestRules.pick(listOf(name)).motions)
    }

    @Test
    fun `the zigzag crosses the middle and back, inside its unit`() {
        val path = AgentPointerTestRules.zigzag(500f, 1000f, 100f)
        assertEquals(10, path.size)
        for (k in path.indices step 2) {
            assertTrue(path[k] in 300f..700f)
            assertTrue(path[k + 1] in 800f..1200f)
        }
        // Each leg goes the other way across.
        val legs = (0 until 4).map { path[2 * it + 2] - path[2 * it] }
        for (k in 0 until 3) assertTrue(legs[k] * legs[k + 1] < 0f)
    }

    @Test
    fun `motions are laid out by a finger's width, smaller on a small screen`() {
        assertEquals(48f * 2.75f, AgentPointerTestRules.unit(1440, 3200, 2.75f), 0.01f)
        assertEquals(40f, AgentPointerTestRules.unit(400, 800, 3f), 0.01f)
    }
}

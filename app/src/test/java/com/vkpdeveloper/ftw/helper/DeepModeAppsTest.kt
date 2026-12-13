package com.vkpdeveloper.ftw.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepModeAppsTest {

    @Test
    fun `nothing picked means the usual list`() {
        assertEquals(DeepModeApps.DEFAULT, DeepModeApps.chosen(null))
        assertEquals(19, DeepModeApps.DEFAULT.size)
        // An empty pick is a real choice: block nothing.
        assertEquals(emptySet<String>(), DeepModeApps.chosen(emptySet()))
    }

    @Test
    fun `allowing messaging takes the messaging apps out and puts them back`() {
        assertFalse(DeepModeApps.allowsMessaging(DeepModeApps.DEFAULT))
        val allowed = DeepModeApps.withMessaging(DeepModeApps.DEFAULT, allow = true)
        assertTrue(DeepModeApps.allowsMessaging(allowed))
        assertTrue("com.instagram.android" in allowed)
        assertFalse("com.whatsapp" in allowed)
        assertEquals(DeepModeApps.DEFAULT, DeepModeApps.withMessaging(allowed, allow = false))
    }

    @Test
    fun `toggling picks and unpicks one app`() {
        val picked = DeepModeApps.toggle(emptySet(), "com.example.game")
        assertEquals(setOf("com.example.game"), picked)
        assertEquals(emptySet<String>(), DeepModeApps.toggle(picked, "com.example.game"))
    }

    @Test
    fun `the file gets clean package names`() {
        assertEquals(listOf("a.b", "c.d"), DeepModeApps.clean(listOf(" c.d", "a.b", "", "a.b")))
    }
}

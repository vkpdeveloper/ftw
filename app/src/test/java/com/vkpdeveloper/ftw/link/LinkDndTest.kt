package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkDndTest {
    @Test
    fun `hidden notifications reach computers only with sync off and show on during do not disturb`() {
        assertTrue(LinkDnd.showsThrough(dndOn = true, sync = false, show = true))
        assertFalse(LinkDnd.showsThrough(dndOn = true, sync = true, show = true))
        assertFalse(LinkDnd.showsThrough(dndOn = true, sync = false, show = false))
        assertFalse(LinkDnd.showsThrough(dndOn = false, sync = false, show = true))
    }

    @Test
    fun `show during do not disturb counts only while sync is off`() {
        assertTrue(LinkDnd.showDuring(sync = false, show = true))
        assertFalse(LinkDnd.showDuring(sync = true, show = true))
        assertFalse(LinkDnd.showDuring(sync = false, show = false))
    }
}

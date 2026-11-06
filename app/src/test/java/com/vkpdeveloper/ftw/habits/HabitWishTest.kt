package com.vkpdeveloper.ftw.habits

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HabitWishTest {
    @Test
    fun `only lines the habit parser accepts are offered`() {
        assertTrue(HabitWish.valid("drink water daily by 8pm", "2026-11-07"))
        assertTrue(HabitWish.valid("gym mon wed fri", "2026-11-07"))
        assertFalse("name too long", HabitWish.valid("I want to drink a lot more water every single day", "2026-11-07"))
        assertFalse("no name", HabitWish.valid("weekdays by 9pm", "2026-11-07"))
        assertTrue(HabitWish.looksLikeWish("I want to drink more water"))
        assertFalse(HabitWish.looksLikeWish("read weekdays"))
    }
}

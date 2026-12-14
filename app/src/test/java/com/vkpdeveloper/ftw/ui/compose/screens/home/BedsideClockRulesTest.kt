package com.vkpdeveloper.ftw.ui.compose.screens.home

import com.vkpdeveloper.ftw.ui.compose.screens.home.BedsideClockRules.Pose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BedsideClockRulesTest {

    @Test
    fun `any plugged source counts as on the charger`() {
        assertFalse(BedsideClockRules.onCharger(plugged = 0))
        assertTrue(BedsideClockRules.onCharger(plugged = AC))
        assertTrue(BedsideClockRules.onCharger(plugged = USB))
        assertTrue(BedsideClockRules.onCharger(plugged = WIRELESS))
    }

    @Test
    fun `on its side reads as a side pose, turned the right way`() {
        assertEquals(Pose.SIDE_CLOCKWISE, BedsideClockRules.pose(ax = 9.6f, ay = 0.4f, az = 1.5f))
        assertEquals(Pose.SIDE_COUNTER_CLOCKWISE, BedsideClockRules.pose(ax = -9.6f, ay = -0.4f, az = 1.5f))
    }

    @Test
    fun `a stand leaning back still counts as on its side`() {
        // About 25° back from upright.
        assertEquals(Pose.SIDE_CLOCKWISE, BedsideClockRules.pose(ax = 8.9f, ay = 0.2f, az = 4.1f))
    }

    @Test
    fun `held up the usual way is upright`() {
        assertEquals(Pose.UPRIGHT, BedsideClockRules.pose(ax = 0.5f, ay = 9.7f, az = 1.0f))
        assertEquals(Pose.UPRIGHT, BedsideClockRules.pose(ax = 0.5f, ay = -9.7f, az = 1.0f))
    }

    @Test
    fun `lying on a table is flat, face up or down`() {
        assertEquals(Pose.FLAT, BedsideClockRules.pose(ax = 0.2f, ay = 0.3f, az = 9.8f))
        assertEquals(Pose.FLAT, BedsideClockRules.pose(ax = 0.2f, ay = 0.3f, az = -9.8f))
    }

    @Test
    fun `near the diagonal it is unsure`() {
        assertEquals(Pose.UNSURE, BedsideClockRules.pose(ax = 6.5f, ay = 6.0f, az = 3.0f))
    }

    @Test
    fun `only standing up or lying flat ends the side pose`() {
        assertTrue(BedsideClockRules.onSide(Pose.SIDE_CLOCKWISE, before = false))
        assertTrue(BedsideClockRules.onSide(Pose.SIDE_COUNTER_CLOCKWISE, before = false))
        assertFalse(BedsideClockRules.onSide(Pose.UPRIGHT, before = true))
        assertFalse(BedsideClockRules.onSide(Pose.FLAT, before = true))
        assertTrue(BedsideClockRules.onSide(Pose.UNSURE, before = true))
        assertFalse(BedsideClockRules.onSide(Pose.UNSURE, before = false))
    }

    @Test
    fun `picked up off the stand and laid flat, the clock goes`() {
        var onSide = false
        for ((ax, ay, az) in listOf(Triple(9.6f, 0.4f, 1.5f), Triple(6.5f, 6.0f, 3.0f), Triple(0.3f, 0.2f, 9.8f))) {
            onSide = BedsideClockRules.onSide(BedsideClockRules.pose(ax, ay, az), onSide)
        }
        assertFalse(onSide)
    }

    @Test
    fun `the clock needs the setting, the charger and the side pose, and not hidden`() {
        assertTrue(BedsideClockRules.shows(enabled = true, onCharger = true, onSide = true, hiddenThisCharge = false))
        assertFalse(BedsideClockRules.shows(enabled = false, onCharger = true, onSide = true, hiddenThisCharge = false))
        assertFalse(BedsideClockRules.shows(enabled = true, onCharger = false, onSide = true, hiddenThisCharge = false))
        assertFalse(BedsideClockRules.shows(enabled = true, onCharger = true, onSide = false, hiddenThisCharge = false))
        assertFalse(BedsideClockRules.shows(enabled = true, onCharger = true, onSide = true, hiddenThisCharge = true))
    }

    private companion object {
        // BatteryManager.BATTERY_PLUGGED_* values, kept here so the test needs no Android classes.
        const val AC = 1
        const val USB = 2
        const val WIRELESS = 4
    }
}

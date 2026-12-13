package com.vkpdeveloper.ftw.ui.compose.screens.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DockTourTest {
    private val all = HomeView.entries.toList()

    @Test
    fun `swiping steps one view at a time and stops at either end`() {
        assertEquals(HomeView.NOTIFICATIONS, stepView(all, HomeView.ESSENTIALS, 1))
        assertEquals(HomeView.TASKS, stepView(all, HomeView.WIDGETS, -1))
        assertNull(stepView(all, HomeView.ESSENTIALS, -1))
        assertNull(stepView(all, HomeView.SETTINGS, 1))
    }

    @Test
    fun `a view missing from the dock steps nowhere`() {
        val views = listOf(HomeView.ESSENTIALS, HomeView.TASKS, HomeView.SETTINGS)
        assertEquals(HomeView.SETTINGS, stepView(views, HomeView.TASKS, 1))
        assertNull(stepView(views, HomeView.WIDGETS, 1))
        assertNull(stepView(views, HomeView.TASKS, 0))
    }

    @Test
    fun `the tour covers the dock, gestures and usage, with home asked first`() {
        fun walk(isDefault: Boolean, emptyHome: Boolean): List<TourStep> =
            generateSequence(TourStep.HOME) { TourStep.after(it, isDefault, emptyHome) }.toList()
        assertEquals(
            listOf(TourStep.HOME, TourStep.SEARCH, TourStep.VIEWS, TourStep.LONG_PRESS, TourStep.GESTURES, TourStep.USAGE),
            walk(isDefault = true, emptyHome = false),
        )
        assertEquals(
            listOf(
                TourStep.HOME, TourStep.DEFAULT_HOME, TourStep.SEARCH, TourStep.VIEWS,
                TourStep.LONG_PRESS, TourStep.GESTURES, TourStep.USAGE,
            ),
            walk(isDefault = false, emptyHome = false),
        )
        // Find apps ends the tour, so on an empty home it comes after the usage question.
        assertEquals(
            listOf(TourStep.HOME, TourStep.SEARCH, TourStep.VIEWS, TourStep.GESTURES, TourStep.USAGE, TourStep.LONG_PRESS),
            walk(isDefault = true, emptyHome = true),
        )
    }

    @Test
    fun `skip asks about usage once`() {
        assertEquals(TourStep.USAGE, TourStep.afterSkip(TourStep.HOME, usageAsked = false))
        assertNull(TourStep.afterSkip(TourStep.HOME, usageAsked = true))
        assertNull(TourStep.afterSkip(TourStep.USAGE, usageAsked = false))
    }

    @Test
    fun `the views line names what the dock holds`() {
        assertEquals("Notifications, Tasks and Settings are one tap away here.", TourStep.viewsLine(all - HomeView.WIDGETS))
        assertEquals(
            "Notifications, Tasks, Widgets and Settings are one tap away here.",
            TourStep.viewsLine(all),
        )
        assertEquals("Settings is one tap away here.", TourStep.viewsLine(listOf(HomeView.ESSENTIALS, HomeView.SETTINGS)))
    }

    @Test
    fun `the gestures line says where to turn on lock only while it is off`() {
        assertEquals("Swipe down for notifications. Double-tap to lock (turn on in Settings).", TourStep.gesturesLine(lockOn = false))
        assertEquals("Swipe down for notifications. Double-tap to lock.", TourStep.gesturesLine(lockOn = true))
    }
}

package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import android.app.Application
import android.view.View
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

// Insets in px, as hex_phone (1080x2400) reports them: Gboard is 883 tall
// including the 63px navigation bar, and the status bar is 136.
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class KeyboardMotionTest {
    private val density = Density(1f)

    private fun motion(current: Int, target: Int, height: Int = 2400) = KeyboardMotion(
        current = WindowInsets(bottom = current),
        target = WindowInsets(bottom = target),
        navigation = WindowInsets(bottom = 63),
        statusBar = WindowInsets(top = 136),
        view = View(RuntimeEnvironment.getApplication()).apply { layout(0, 0, 1080, height) },
    )

    @Test
    fun followsAKeyboardThatReportsItsRealHeight() {
        assertEquals(337, motion(current = 400, target = 883).lift(density))
    }

    // Gboard starting cold sometimes reports its whole window, everything
    // below the status bar, for its first show, then corrects it.
    @Test
    fun ridesAMisreportedShowAtTheLastRealHeight() {
        motion(current = 883, target = 883).lift(density)
        assertEquals(410, motion(current = 1132, target = 2264).lift(density))
    }

    @Test
    fun staysPutOnAMisreportedShowBeforeAnyRealHeight() {
        assertEquals(0, motion(current = 1182, target = 2364, height = 2500).lift(density))
    }

    @Test
    fun goesDownFromAMisreportedHeightAtTheRealOne() {
        motion(current = 883, target = 883).lift(density)
        assertEquals(820, motion(current = 2250, target = 0).lift(density))
        assertEquals(437, motion(current = 500, target = 0).lift(density))
    }

    // Before the window's first layout its height reads 0.
    @Test
    fun followsTheInsetsBeforeTheWindowHasAHeight() {
        assertEquals(0, motion(current = 0, target = 0, height = 0).lift(density))
        assertEquals(337, motion(current = 400, target = 883, height = 0).lift(density))
    }
}

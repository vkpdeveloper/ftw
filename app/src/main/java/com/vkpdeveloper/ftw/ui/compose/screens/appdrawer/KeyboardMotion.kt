package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import android.view.View
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * The software keyboard's lift above the navigation bar, in pixels, as it
 * shows and hides. Follows the system's own keyboard animation frame by frame.
 *
 * Read [lift] from layout or draw lambdas, so following the keyboard never
 * recomposes anything.
 */
@Stable
class KeyboardMotion internal constructor(
    private val current: WindowInsets,
    private val target: WindowInsets,
    private val navigation: WindowInsets,
    private val statusBar: WindowInsets,
    private val view: View,
) {
    fun lift(density: Density): Int {
        val heading = target.getBottom(density)
        val now = current.getBottom(density)
        if (!leavesNoRoom(heading, density)) {
            liftOf(heading, density).takeIf { it > 0 }?.let { knownLift = it to windowHeight() }
            // Going down from a misreported height: hold at the real one
            // until the keyboard passes it.
            return if (leavesNoRoom(now, density)) minOf(liftOf(now, density), realLift()) else liftOf(now, density)
        }
        // A keyboard starting cold can report its whole window, nearly the
        // full screen, for its first show and correct it a moment later.
        // Following that throws the page off the top and back. Ride its
        // progress with the height it really had last time instead, or stay
        // put if it hasn't shown at this window size yet.
        return (realLift() * now.toFloat() / heading).roundToInt()
    }

    /** True while a keyboard is up or on its way up. */
    fun isUp(density: Density): Boolean = liftOf(target.getBottom(density), density) > 0

    private fun realLift(): Int = knownLift?.takeIf { it.second == windowHeight() }?.first ?: 0

    private fun leavesNoRoom(imeBottom: Int, density: Density): Boolean {
        val window = windowHeight()
        // Height is 0 until the window's first layout: nothing to judge by yet.
        if (imeBottom == 0 || window == 0) return false
        return imeBottom + statusBar.getTop(density) > window - with(density) { MIN_ROOM.roundToPx() }
    }

    private fun windowHeight(): Int = view.rootView.height

    private fun liftOf(imeBottom: Int, density: Density): Int =
        (imeBottom - navigation.getBottom(density)).coerceAtLeast(0)
}

/** Less room than this above a keyboard means it isn't reporting its real height. */
private val MIN_ROOM = 48.dp

/** The last real keyboard lift, with the window height it was seen at (a turn changes both). */
private var knownLift: Pair<Int, Int>? = null

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun rememberKeyboardMotion(): KeyboardMotion {
    val current = WindowInsets.ime
    val target = WindowInsets.imeAnimationTarget
    val navigation = WindowInsets.navigationBars
    // FTW hides the status bar, but the keyboard's window still starts below it.
    val statusBar = WindowInsets.statusBarsIgnoringVisibility
    val view = LocalView.current
    return remember(current, target, navigation, statusBar, view) {
        KeyboardMotion(current, target, navigation, statusBar, view)
    }
}

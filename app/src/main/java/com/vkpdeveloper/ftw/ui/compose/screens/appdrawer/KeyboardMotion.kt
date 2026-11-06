package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Density

/**
 * The software keyboard's lift above the navigation bar, in pixels: where it
 * is this frame and where its running show or hide is heading. Both follow
 * the system's own keyboard animation frame by frame.
 *
 * Read it from draw or layout lambdas (graphicsLayer, offset), so following
 * the keyboard never recomposes or re-measures anything.
 */
@Stable
class KeyboardMotion internal constructor(
    private val current: WindowInsets,
    private val target: WindowInsets,
    private val navigation: WindowInsets,
) {
    fun lift(density: Density): Int = liftOf(current, density)

    fun targetLift(density: Density): Int = liftOf(target, density)

    /** How far below its laid-out spot content placed for [targetLift] has to be drawn this frame. */
    fun lag(density: Density): Int = targetLift(density) - lift(density)

    private fun liftOf(insets: WindowInsets, density: Density): Int =
        (insets.getBottom(density) - navigation.getBottom(density)).coerceAtLeast(0)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun rememberKeyboardMotion(): KeyboardMotion {
    val current = WindowInsets.ime
    val target = WindowInsets.imeAnimationTarget
    val navigation = WindowInsets.navigationBars
    return remember(current, target, navigation) { KeyboardMotion(current, target, navigation) }
}

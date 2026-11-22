package com.vkpdeveloper.ftw.ui.compose.gesture

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.abs

/**
 * A pill that goes away with a sideways swipe: it follows the finger and
 * fades, then past a third of its width, or on a fling, slides off and calls
 * [onDismiss]; otherwise it springs back. The drag is consumed, so a parent's
 * own sideways swipe (home's profile switch) never sees it, while taps inside
 * still work. A new [key] puts the pill back in place.
 */
@Composable
fun SwipeAway(
    key: Any?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val dismiss by rememberUpdatedState(onDismiss)
    val state = remember(key, density) {
        SwipeToDismissBoxState(
            initialValue = SwipeToDismissBoxValue.Settled,
            density = density,
            positionalThreshold = { width -> width / 3f },
        )
    }
    LaunchedEffect(state, state.currentValue) {
        if (state.currentValue != SwipeToDismissBoxValue.Settled) dismiss()
    }
    SwipeToDismissBox(state = state, backgroundContent = {}, modifier = modifier) {
        Box(
            Modifier.graphicsLayer {
                val offset = runCatching { state.requireOffset() }.getOrDefault(0f)
                alpha = if (size.width > 0f) 1f - (abs(offset) / size.width).coerceIn(0f, 1f) else 1f
            },
        ) { content() }
    }
}

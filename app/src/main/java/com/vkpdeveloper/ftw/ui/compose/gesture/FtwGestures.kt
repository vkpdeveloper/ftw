package com.vkpdeveloper.ftw.ui.compose.gesture

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Mirrors OnSwipeTouchListener / ViewSwipeTouchListener:
 * - swipes (up/down/left/right) using a velocity-like distance threshold
 * - single tap, double tap, long press
 *
 * Velocity tracking in Compose's pointerInput is approximated via total drag distance
 * which works well for this app's gesture patterns.
 */

private const val SWIPE_THRESHOLD_DP = 100

data class FtwGestures(
    val onClick: (() -> Unit)? = null,
    val onDoubleClick: (() -> Unit)? = null,
    val onLongClick: (() -> Unit)? = null,
    val onSwipeUp: (() -> Unit)? = null,
    val onSwipeDown: (() -> Unit)? = null,
    val onSwipeLeft: (() -> Unit)? = null,
    val onSwipeRight: (() -> Unit)? = null,
)

@Composable
fun Modifier.ftwGestures(gestures: FtwGestures): Modifier {
    val updatedGestures = rememberUpdatedState(gestures)
    val density = LocalDensity.current
    val swipeThresholdPx = remember(density) {
        with(density) { SWIPE_THRESHOLD_DP.dp.toPx() }
    }

    return this
        .pointerInput(Unit) {
            detectTapGestures(
                onTap = { updatedGestures.value.onClick?.invoke() },
                onDoubleTap = { updatedGestures.value.onDoubleClick?.invoke() },
                onLongPress = { updatedGestures.value.onLongClick?.invoke() },
            )
        }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    var totalDx = 0f
                    var totalDy = 0f
                    // Wait for first finger down
                    val down = awaitPointerEvent()
                    if (down.changes.none { it.pressed }) continue

                    // Track movement until all fingers up
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue
                        if (change.pressed) {
                            totalDx += change.position.x - change.previousPosition.x
                            totalDy += change.position.y - change.previousPosition.y
                        } else {
                            // Pointer up — evaluate swipe
                            if (abs(totalDx) > abs(totalDy)) {
                                if (abs(totalDx) > swipeThresholdPx) {
                                    if (totalDx > 0) updatedGestures.value.onSwipeRight?.invoke()
                                    else updatedGestures.value.onSwipeLeft?.invoke()
                                }
                            } else {
                                if (abs(totalDy) > swipeThresholdPx) {
                                    if (totalDy < 0) updatedGestures.value.onSwipeUp?.invoke()
                                    else updatedGestures.value.onSwipeDown?.invoke()
                                }
                            }
                            break
                        }
                    }
                }
            }
        }
}

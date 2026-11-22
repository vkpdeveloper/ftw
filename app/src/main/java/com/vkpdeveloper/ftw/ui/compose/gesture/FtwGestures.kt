package com.vkpdeveloper.ftw.ui.compose.gesture

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Mirrors the legacy `OnSwipeTouchListener` / `ViewSwipeTouchListener`:
 * - swipes (up / down / left / right) detected from displacement OR velocity
 * - single tap, double tap, long press
 *
 * Why both distance and velocity?  The Android `GestureDetector` triggers
 * on `onFling` (which is velocity-driven), so quick flicks that travel
 * less than the distance threshold still register.  An earlier all-Compose
 * version used distance only, which caused fast flicks to be ignored —
 * a frequent cause of "swipe up didn't open the drawer" reports.
 *
 * Why filter consumed changes?  When this modifier is applied to a parent
 * Box that contains a scrollable child (e.g. the AppDrawer's `LazyColumn`),
 * the child consumes drag events while it scrolls.  Counting those would
 * make every list scroll fire a spurious swipe on release.  We only sum
 * deltas from changes that nobody else has consumed, and once a child has
 * taken over the drag the gesture fires no swipe at all: the few unconsumed
 * moves before the list passes its touch slop are fast enough to read as a
 * flick, which pulled the notification shade down mid-scroll. Surfaces that
 * want a pull at the top of a list use a nested-scroll connection instead.
 */

private const val SWIPE_DISTANCE_DP = 48
private const val SWIPE_VELOCITY_DP_PER_S = 250

data class FtwGestures(
    val onClick: (() -> Unit)? = null,
    val onDoubleClick: (() -> Unit)? = null,
    val onLongClick: (() -> Unit)? = null,
    val onSwipeUp: (() -> Unit)? = null,
    val onSwipeDown: (() -> Unit)? = null,
    val onSwipeLeft: (() -> Unit)? = null,
    val onSwipeRight: (() -> Unit)? = null,
    // Sideways swipes fire only when the touch went down above this y, in the
    // modifier's own coordinates. Read at release, so it may follow layout.
    val sidewaysAbove: (() -> Float)? = null,
    // Live travel of the unconsumed drag since touch-down, then its end (true
    // when it fired onSwipeUp). Lets a surface follow the finger.
    val onDrag: ((Offset) -> Unit)? = null,
    val onDragEnd: ((swipedUp: Boolean) -> Unit)? = null,
)

private class PointerTravel {
    var pastSlop = false
}

@Composable
fun Modifier.ftwGestures(gestures: FtwGestures): Modifier {
    val updatedGestures = rememberUpdatedState(gestures)
    val travel = remember { PointerTravel() }
    val density = LocalDensity.current
    val swipeDistancePx = remember(density) {
        with(density) { SWIPE_DISTANCE_DP.dp.toPx() }
    }
    val swipeVelocityPx = remember(density) {
        with(density) { SWIPE_VELOCITY_DP_PER_S.dp.toPx() }
    }

    return this
        .pointerInput(Unit) {
            // Tap, double tap and long press live in their own pointerInput
            // so they cooperate with the swipe detector below. detectTapGestures
            // only cancels on consumption, not on movement: a slow swipe still
            // reached the long-press timeout, so swiping up on home opened
            // Settings. Once the pointer passes touch slop it is a drag, and
            // none of these fire.
            detectTapGestures(
                onTap = { if (!travel.pastSlop) updatedGestures.value.onClick?.invoke() },
                onDoubleTap = { if (!travel.pastSlop) updatedGestures.value.onDoubleClick?.invoke() },
                onLongPress = { if (!travel.pastSlop) updatedGestures.value.onLongClick?.invoke() },
            )
        }
        .pointerInput(Unit) {
            awaitEachGesture {
                // requireUnconsumed=false — the tap detector above may
                // have already inspected this down event; that should
                // not stop us from tracking a potential swipe.
                val down = awaitFirstDown(requireUnconsumed = false)
                val pointerId = down.id
                val startPosition = down.position
                travel.pastSlop = false
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)

                var lastUnconsumedPosition = down.position
                var childDragged = false

                // Pump events for the *initial* pointer only.  Additional
                // pointers from a second finger or palm touch are ignored
                // so they cannot corrupt the displacement we accumulate.
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == pointerId }
                        ?: continue

                    if ((change.position - startPosition).getDistance() > viewConfiguration.touchSlop) {
                        travel.pastSlop = true
                    }

                    // A consumed move (not the down or up, which tap
                    // detectors consume) means a child is scrolling or
                    // dragging: the gesture is theirs.
                    if (change.isConsumed && change.pressed && change.previousPressed) {
                        childDragged = true
                    }

                    if (!change.isConsumed) {
                        // Only feed unconsumed motion into the tracker.
                        // This is what lets a parent ftwGestures coexist
                        // with a child LazyColumn — list scrolls are
                        // consumed, drags on empty / search-bar regions
                        // are not.
                        tracker.addPosition(change.uptimeMillis, change.position)
                        lastUnconsumedPosition = change.position
                        updatedGestures.value.onDrag?.invoke(change.position - startPosition)
                    }

                    if (!change.pressed) {
                        // Pointer up — evaluate.
                        val totalDx = lastUnconsumedPosition.x - startPosition.x
                        val totalDy = lastUnconsumedPosition.y - startPosition.y
                        val velocity = tracker.calculateVelocity()
                        val dxAbs = abs(totalDx)
                        val dyAbs = abs(totalDy)
                        val vxAbs = abs(velocity.x)
                        val vyAbs = abs(velocity.y)

                        // Whichever axis dominates wins.  A swipe fires if
                        // the user travelled far enough OR flicked fast
                        // enough on that axis — matches the legacy fling
                        // behaviour and restores quick-flick detection.
                        var swipedUp = false
                        if (childDragged) {
                            // Owned by a child; see the note at the top.
                        } else if (dxAbs > dyAbs) {
                            val sidewaysAbove = updatedGestures.value.sidewaysAbove?.invoke() ?: Float.POSITIVE_INFINITY
                            if (startPosition.y < sidewaysAbove && (dxAbs > swipeDistancePx || vxAbs > swipeVelocityPx)) {
                                if (totalDx > 0) updatedGestures.value.onSwipeRight?.invoke()
                                else updatedGestures.value.onSwipeLeft?.invoke()
                            }
                        } else if (dyAbs > swipeDistancePx || vyAbs > swipeVelocityPx) {
                            if (totalDy < 0) {
                                updatedGestures.value.onSwipeUp?.let { it(); swipedUp = true }
                            } else {
                                updatedGestures.value.onSwipeDown?.invoke()
                            }
                        }
                        updatedGestures.value.onDragEnd?.invoke(swipedUp)
                        break
                    }
                }
            }
        }
}

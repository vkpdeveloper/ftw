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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
 *
 * With TalkBack on, these gestures can't be made, so each one is also a semantics action.
 * A control (an app name, a chip) reads as one button: its tap and hold are its
 * click and long click. A [FtwGestures.surface] (a whole page) is no button:
 * only its labelled gestures are offered, as actions on a node named [FtwGestures.label].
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
    // What TalkBack calls each gesture; see the note at the top.
    val labels: GestureLabels = GestureLabels(),
    val surface: Boolean = false,
    val label: String? = null,
)

/** TalkBack's words for each gesture. One with no words stays touch-only, except a control's tap and hold. */
data class GestureLabels(
    val click: String? = null,
    val longClick: String? = null,
    val doubleClick: String? = null,
    val swipeUp: String? = null,
    val swipeDown: String? = null,
    val swipeLeft: String? = null,
    val swipeRight: String? = null,
)

/** The labelled gestures, in the order TalkBack lists them. A surface offers its taps here too. */
internal fun FtwGestures.accessibilityActions(): List<Pair<String, () -> Unit>> = listOfNotNull(
    if (surface) labels.click?.let { l -> onClick?.let { l to it } } else null,
    if (surface) labels.longClick?.let { l -> onLongClick?.let { l to it } } else null,
    labels.doubleClick?.let { l -> onDoubleClick?.let { l to it } },
    labels.swipeUp?.let { l -> onSwipeUp?.let { l to it } },
    labels.swipeDown?.let { l -> onSwipeDown?.let { l to it } },
    labels.swipeLeft?.let { l -> onSwipeLeft?.let { l to it } },
    labels.swipeRight?.let { l -> onSwipeRight?.let { l to it } },
)

/**
 * Click, long click, role and actions for [gestures]. Read through [current] when
 * an action runs, so it calls the newest lambdas. Touch handling is untouched.
 */
private fun Modifier.gestureSemantics(gestures: FtwGestures, current: () -> FtwGestures): Modifier {
    val actions = gestures.accessibilityActions()
    val control = !gestures.surface && (gestures.onClick != null || gestures.onLongClick != null)
    if (!control && actions.isEmpty() && gestures.label == null) return this
    return semantics(mergeDescendants = control) {
        gestures.label?.let { contentDescription = it }
        if (control) {
            if (gestures.onClick != null) {
                role = Role.Button
                onClick(label = gestures.labels.click) { current().onClick?.invoke(); true }
            }
            if (gestures.onLongClick != null) {
                onLongClick(label = gestures.labels.longClick) { current().onLongClick?.invoke(); true }
            }
        }
        if (actions.isNotEmpty()) {
            customActions = actions.map { (label, _) ->
                CustomAccessibilityAction(label) {
                    current().accessibilityActions().firstOrNull { it.first == label }?.second?.invoke()
                    true
                }
            }
        }
    }
}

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

    // Only wait for a second tap where a double tap does something: otherwise
    // every tap would sit out the double-tap timeout before it fired.
    val doubleTaps = gestures.onDoubleClick != null

    return this
        .gestureSemantics(gestures) { updatedGestures.value }
        .pointerInput(doubleTaps) {
            // Tap, double tap and long press live in their own pointerInput
            // so they cooperate with the swipe detector below. detectTapGestures
            // only cancels on consumption, not on movement: a slow swipe still
            // reached the long-press timeout, so swiping up on home opened
            // Settings. Once the pointer passes touch slop it is a drag, and
            // none of these fire.
            detectTapGestures(
                onTap = { if (!travel.pastSlop) updatedGestures.value.onClick?.invoke() },
                onDoubleTap = if (doubleTaps) {
                    { if (!travel.pastSlop) updatedGestures.value.onDoubleClick?.invoke() }
                } else null,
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

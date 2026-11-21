package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.compose.ui.graphics.Color
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.launch

/** The small pill a long-press on empty home space shows above the dock. */
@Composable
fun EditHomePrompt(onClick: () -> Unit, modifier: Modifier = Modifier, text: String = "Edit home page") {
    val press = remember { MutableInteractionSource() }
    FtwText(
        text = text,
        style = FtwTheme.typography.textSmall.copy(fontWeight = FontWeight.SemiBold),
        modifier = modifier
            .homePress(press)
            .homeSurface()
            .clickable(interactionSource = press, indication = homeIndication(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 14.dp),
    )
}

/** Takes the dock's place while home is being edited. */
@Composable
fun EditHomeDone(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val glass = isGlass
    val press = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .padding(horizontal = 20.dp)
            .homePress(press)
            .fillMaxWidth()
            .height(DOCK_HEIGHT)
            // Glass: a brighter capsule than the dock, so Done still reads as the main action.
            .homeSurface(tint = Color.White.copy(alpha = 0.24f), paper = FtwTheme.colors.primary)
            .clickable(interactionSource = press, indication = homeIndication(), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        FtwText(
            text = "Done",
            style = FtwTheme.typography.textSmall.copy(fontWeight = FontWeight.Bold),
            color = if (glass) FtwTheme.colors.primary else FtwTheme.colors.primaryInverse,
        )
    }
}

/**
 * A column of rows the user can drag into a new order while [editing].
 * The order lives here during a drag and is handed to [onReorder] on drop.
 * Rows slide out of the way instead of jumping when the dragged one passes them.
 */
@Composable
fun <T : Any> ReorderableColumn(
    items: List<T>,
    keyOf: (T) -> Any,
    editing: Boolean,
    onReorder: (List<T>) -> Unit,
    verticalArrangement: Arrangement.Vertical,
    horizontalAlignment: Alignment.Horizontal,
    rowSpacing: Dp,
    modifier: Modifier = Modifier,
    /** Shape of a row's edit surface: a pill for names, a rounded card for widgets. */
    rowShape: Shape = CircleShape,
    /** Above the first row and after the last, in the same column, so they follow its alignment. */
    header: @Composable () -> Unit = {},
    footer: @Composable () -> Unit = {},
    row: @Composable (item: T, index: Int, rowModifier: Modifier) -> Unit,
) {
    val context = LocalContext.current
    val reorder by rememberUpdatedState(onReorder)
    val scope = rememberCoroutineScope()
    var order by remember(items) { mutableStateOf(items) }
    var draggingKey by remember { mutableStateOf<Any?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val heights = remember { mutableStateMapOf<Any, Int>() }

    Column(
        modifier = modifier,
        verticalArrangement = verticalArrangement,
        horizontalAlignment = horizontalAlignment,
    ) {
        header()
        order.forEachIndexed { index, item ->
            val k = keyOf(item)
            // Keyed so a row keeps its state and its running drag when it changes place.
            key(k) {
            val slide = remember(k) { Animatable(0f) }
            var lastY by remember(k) { mutableStateOf<Float?>(null) }
            val lifted = draggingKey == k
            val lift by animateFloatAsState(if (lifted) 1f else 0f, tween(150), label = "lift")
            val editModifier = if (!editing) Modifier else Modifier
                .zIndex(if (lifted) 1f else 0f)
                .graphicsLayer {
                    translationY = if (lifted) dragOffset else slide.value
                    scaleX = 1f + 0.06f * lift
                    scaleY = 1f + 0.06f * lift
                }
                .homeSurface(shape = rowShape, cornerRadius = if (rowShape == CircleShape) 999.dp else 24.dp)
                .pointerInput(k, items) {
                    detectDragGestures(
                        onDragStart = {
                            draggingKey = k
                            dragOffset = 0f
                            context.hapticTick()
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            dragOffset += amount.y
                            val at = order.indexOfFirst { keyOf(it) == k }
                            val next = order.getOrNull(at + 1)
                            val prev = order.getOrNull(at - 1)
                            val half = (heights[k] ?: 0) / 2f
                            if (next != null && dragOffset > half) {
                                order = order.toMutableList().apply { add(at + 1, removeAt(at)) }
                                dragOffset -= heights[keyOf(next)] ?: 0
                                context.hapticTick()
                            } else if (prev != null && dragOffset < -half) {
                                order = order.toMutableList().apply { add(at - 1, removeAt(at)) }
                                dragOffset += heights[keyOf(prev)] ?: 0
                                context.hapticTick()
                            }
                        },
                        onDragEnd = {
                            reorder(order)
                            scope.launch {
                                animate(dragOffset, 0f, animationSpec = tween(160)) { value, _ -> dragOffset = value }
                                draggingKey = null
                            }
                        },
                        onDragCancel = {
                            draggingKey = null
                            dragOffset = 0f
                        },
                    )
                }
            // Placed first so it sees the row's slot, not its drag translation.
            val placed = Modifier.onPlaced { coords ->
                heights[k] = coords.size.height
                val y = coords.positionInParent().y
                val previous = lastY
                lastY = y
                if (previous != null && previous != y && draggingKey != k) {
                    scope.launch {
                        slide.snapTo(slide.value + previous - y)
                        slide.animateTo(0f, tween(180))
                    }
                }
            }
            row(item, index, placed.padding(vertical = rowSpacing).then(editModifier))
            }
        }
        footer()
    }
}

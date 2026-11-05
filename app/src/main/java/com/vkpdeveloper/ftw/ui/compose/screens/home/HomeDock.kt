package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.runtime.LaunchedEffect
import com.vkpdeveloper.ftw.tasks.TaskItem
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/** The surfaces of the home screen, in dock order. */
enum class HomeView(@DrawableRes val icon: Int, val label: String) {
    ESSENTIALS(R.drawable.ic_hi_essentials, "Essentials"),
    NOTIFICATIONS(R.drawable.ic_hi_notifications, "Notifications"),
    TASKS(R.drawable.ic_hi_tasks, "Tasks"),
    SETTINGS(R.drawable.ic_hi_settings, "Settings"),
}

/**
 * On Tasks the dock's search pill is a field for a new task instead. While it
 * has focus ([typing]) the view button slides away and the field takes the
 * whole width, growing upward when the task wraps. [editing] means the draft
 * is an existing task being changed: the field takes focus with the cursor at
 * the end, and shows a pencil instead of the plus.
 */
class DockTaskField(
    val draft: String,
    val placeholder: String,
    val enabled: Boolean,
    val typing: Boolean,
    val editing: Boolean,
    val onDraftChange: (String) -> Unit,
    val onTypingChange: (Boolean) -> Unit,
    val onSubmit: () -> Unit,
)

val DOCK_HEIGHT = 52.dp
val DOCK_BOTTOM_MARGIN = 12.dp

/** Pill and button fill. */
@Composable
internal fun dockSurface(): Color =
    if (isDarkInk()) Color.White.copy(alpha = 0.11f) else Color.Black.copy(alpha = 0.07f)

@Composable
private fun dockSelected(): Color =
    if (isDarkInk()) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.09f)

@Composable
internal fun isDarkInk(): Boolean = FtwTheme.colors.primaryInverse == Color.Black

private val DOCK_GAP = 10.dp
private val DOCK_SIDE_PADDING = 20.dp

/**
 * Bottom bar of the home screen. Collapsed, it is a search pill plus a round
 * button showing the current view. Tapping that button morphs the two: the
 * search pill shrinks into a circle and the button stretches into a pill
 * holding every view.
 */
@Composable
fun HomeDock(
    current: HomeView,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (HomeView) -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    taskField: DockTaskField? = null,
) {
    // 0 = search pill + view circle, 1 = search circle + switcher pill.
    val progress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
        label = "homeDockMorph",
    )
    // 0 = field beside the view button, 1 = field alone across the dock.
    val typing by animateFloatAsState(
        targetValue = if (taskField?.typing == true) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
        label = "homeDockTyping",
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = DOCK_SIDE_PADDING),
    ) {
        // The spring may overshoot; clamp so the circles never squash into ovals.
        val shape = progress.coerceIn(0f, 1f)
        val type = typing.coerceIn(0f, 1f)
        val wideWidth = maxWidth - DOCK_HEIGHT - DOCK_GAP
        // Typing hands the view button's width and the gap to the field.
        val switcherWidth = lerp(lerp(DOCK_HEIGHT, wideWidth, shape), 0.dp, type)
        val searchWidth = lerp(lerp(wideWidth, DOCK_HEIGHT, shape), maxWidth, type)

        // Bottom-aligned so a field that grows to more lines grows upward.
        Row(verticalAlignment = Alignment.Bottom) {
            if (taskField != null) {
                TaskFieldShape(
                    field = taskField,
                    progress = shape,
                    expanded = expanded,
                    // Laid out at least as wide as the resting pill, so the
                    // morph into the close circle clips the text, never re-wraps it.
                    layoutWidth = maxOf(searchWidth, wideWidth),
                    onClose = { onExpandedChange(false) },
                    modifier = Modifier.width(searchWidth),
                )
            } else {
                SearchShape(
                    progress = shape,
                    expanded = expanded,
                    onClick = { if (expanded) onExpandedChange(false) else onSearch() },
                    modifier = Modifier.width(searchWidth),
                )
            }
            if (type < 1f) {
                Spacer(Modifier.width(DOCK_GAP * (1f - type)))
                SwitcherShape(
                    current = current,
                    expanded = expanded,
                    progress = shape,
                    contentWidth = wideWidth,
                    onExpand = { onExpandedChange(true) },
                    onSelect = { onSelect(it); onExpandedChange(false) },
                    modifier = Modifier
                        .width(switcherWidth)
                        .graphicsLayer {
                            alpha = 1f - type
                            scaleX = 1f - 0.3f * type
                            scaleY = 1f - 0.3f * type
                        },
                )
            }
        }
    }
}

/** Search pill when collapsed; a close button once the switcher is open. */
@Composable
private fun SearchShape(progress: Float, expanded: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .height(DOCK_HEIGHT)
            .clip(CircleShape)
            .background(dockSurface())
            .clickable(
                onClickLabel = if (expanded) "Close" else "Search apps",
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        // Laid out at its natural width so the label is clipped by the
        // shrinking shape instead of being re-wrapped every frame. The start
        // padding centres the icon once the shape is a circle.
        Row(
            modifier = Modifier
                .wrapContentWidth(align = Alignment.Start, unbounded = true)
                .padding(start = (DOCK_HEIGHT - SEARCH_ICON_SIZE) / 2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Search turns into close: one fades and turns out as the other
            // fades and turns in.
            Box(modifier = Modifier.size(SEARCH_ICON_SIZE)) {
                Icon(
                    painter = painterResource(R.drawable.ic_hi_search),
                    contentDescription = if (expanded) null else "Search",
                    tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            alpha = 1f - progress
                            rotationZ = 90f * progress
                        },
                )
                Icon(
                    painter = painterResource(R.drawable.ic_hi_close),
                    contentDescription = if (expanded) "Close" else null,
                    tint = FtwTheme.colors.primary.copy(alpha = 0.85f),
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            alpha = progress
                            rotationZ = -90f * (1f - progress)
                        },
                )
            }
            Spacer(Modifier.width(10.dp))
            FtwText(
                text = "Search apps",
                style = searchLabelStyle(),
                alpha = 0.55f * (1f - progress),
                maxLines = 1,
            )
        }
    }
}

/**
 * The search pill's Tasks face: a field for a new task. It grows a line at a
 * time as the task wraps (up to [TASK_FIELD_MAX_LINES], then scrolls) and
 * turns into the same close button as search when the switcher opens.
 */
@Composable
private fun TaskFieldShape(
    field: DockTaskField,
    progress: Float,
    expanded: Boolean,
    layoutWidth: Dp,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    val density = LocalDensity.current
    var fieldHeight by remember { mutableStateOf(0.dp) }
    val grown by animateDpAsState(
        targetValue = maxOf(DOCK_HEIGHT, fieldHeight + TASK_FIELD_VERTICAL_PADDING * 2),
        animationSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMedium),
        label = "taskFieldHeight",
    )
    // Same size as the "Search apps" label it stands in for.
    val textStyle = searchLabelStyle().copy(color = FtwTheme.colors.primary)
    val iconStart = (DOCK_HEIGHT - SEARCH_ICON_SIZE) / 2
    // Held as a TextFieldValue so a draft set from outside (a task put in for
    // editing) lands with the cursor at its end rather than its start.
    var value by remember { mutableStateOf(TextFieldValue(field.draft, TextRange(field.draft.length))) }
    if (value.text != field.draft) value = TextFieldValue(field.draft, TextRange(field.draft.length))
    LaunchedEffect(field.editing) {
        if (field.editing) focusRequester.requestFocus()
    }

    Box(
        modifier = modifier
            // The close circle is always dock height, however tall the draft.
            .height(lerp(grown, DOCK_HEIGHT, progress))
            .clip(RoundedCornerShape(DOCK_HEIGHT / 2))
            .background(dockSurface())
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = expanded || field.enabled,
                onClickLabel = if (expanded) "Close" else field.placeholder,
                role = Role.Button,
                onClick = { if (expanded) onClose() else focusRequester.requestFocus() },
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier
                .wrapContentWidth(align = Alignment.Start, unbounded = true)
                .padding(start = iconStart),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(SEARCH_ICON_SIZE)) {
                Icon(
                    painter = painterResource(if (field.editing) R.drawable.ic_hi_rename else R.drawable.ic_hi_plus),
                    contentDescription = null,
                    tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            alpha = 1f - progress
                            rotationZ = 90f * progress
                        },
                )
                Icon(
                    painter = painterResource(R.drawable.ic_hi_close),
                    contentDescription = if (expanded) "Close" else null,
                    tint = FtwTheme.colors.primary.copy(alpha = 0.85f),
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            alpha = progress
                            rotationZ = -90f * (1f - progress)
                        },
                )
            }
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                value = value,
                onValueChange = { next ->
                    // Enter from a keyboard that ignores Done (hardware ones
                    // do) arrives as a single typed line break: treat it as
                    // Done. A pasted line break just becomes a space.
                    val enter = '\n' in next.text && next.text.length == field.draft.length + 1
                    val clean = if (enter) next.text.replace("\n", "") else next.text.replace('\n', ' ')
                    val capped = clean.take(TaskItem.MAX_TEXT_LENGTH)
                    value = if (capped == next.text) next else TextFieldValue(capped, TextRange(capped.length))
                    field.onDraftChange(capped)
                    if (enter) field.onSubmit()
                },
                enabled = field.enabled && !expanded,
                textStyle = textStyle,
                cursorBrush = SolidColor(FtwTheme.colors.primary),
                maxLines = TASK_FIELD_MAX_LINES,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { field.onSubmit() }),
                modifier = Modifier
                    .width(layoutWidth - iconStart - SEARCH_ICON_SIZE - 10.dp - 20.dp)
                    .focusRequester(focusRequester)
                    // A hardware Enter submits on release and both halves are
                    // swallowed. Submitting on press lets submit drop focus,
                    // and the stray release then clicks whatever takes focus
                    // next (a habit pill, a task row).
                    .onPreviewKeyEvent { event ->
                        if (event.key != Key.Enter && event.key != Key.NumPadEnter) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyUp) field.onSubmit()
                        true
                    }
                    .onFocusChanged { field.onTypingChange(it.isFocused) }
                    .onSizeChanged { fieldHeight = with(density) { it.height.toDp() } }
                    .graphicsLayer { alpha = 1f - progress },
                decorationBox = { inner ->
                    Box {
                        if (field.draft.isEmpty()) {
                            FtwText(
                                text = field.placeholder,
                                style = textStyle,
                                alpha = 0.55f,
                                maxLines = 1,
                            )
                        }
                        inner()
                    }
                },
            )
        }
    }
}

@Composable
private fun searchLabelStyle(): TextStyle =
    FtwTheme.typography.textSmall.copy(fontSize = FtwTheme.typography.textSmall.fontSize * 0.9f)

private const val TASK_FIELD_MAX_LINES = 4
private val TASK_FIELD_VERTICAL_PADDING = 15.dp
private val SEARCH_ICON_SIZE = 20.dp
private val SWITCHER_BUBBLE = 44.dp

@Composable
private fun SwitcherShape(
    current: HomeView,
    expanded: Boolean,
    progress: Float,
    contentWidth: Dp,
    onExpand: () -> Unit,
    onSelect: (HomeView) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(DOCK_HEIGHT)
            .clip(CircleShape)
            .background(dockSurface()),
        contentAlignment = Alignment.Center,
    ) {
        // Collapsed face: just the current view. Gone within the first third
        // so it never ghosts over the icons fading in.
        if (progress < 1f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = (1f - progress * 3f).coerceAtLeast(0f) }
                    .then(
                        if (expanded) Modifier
                        else Modifier.clickable(onClickLabel = current.label, role = Role.Button, onClick = onExpand),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(current.icon),
                    contentDescription = current.label,
                    tint = FtwTheme.colors.primary.copy(alpha = 0.85f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        // Open face: laid out at the full pill width and revealed by the
        // growing clip, so the icons never squash mid-animation. It fades in
        // only after the collapsed face is gone, so the two never overlap.
        if (progress > 0f) {
            Row(
                modifier = Modifier
                    .requiredWidth(contentWidth)
                    .padding(horizontal = 4.dp)
                    .graphicsLayer { alpha = ((progress * 3f - 1f) / 2f).coerceIn(0f, 1f) },
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HomeView.entries.forEach { view ->
                    SwitcherIcon(view.icon, view.label, selected = view == current, enabled = expanded, onClick = { onSelect(view) })
                }
            }
        }
    }
}

@Composable
private fun SwitcherIcon(
    @DrawableRes icon: Int,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val selectedAlpha by animateFloatAsState(if (selected) 1f else 0f, tween(200), label = "switcherSelected")
    Box(
        modifier = Modifier
            .size(SWITCHER_BUBBLE)
            .clip(CircleShape)
            .background(dockSelected().copy(alpha = dockSelected().alpha * selectedAlpha))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClickLabel = label,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = label,
            tint = FtwTheme.colors.primary,
            modifier = Modifier
                .size(22.dp)
                .graphicsLayer { alpha = 0.6f + 0.4f * selectedAlpha },
        )
    }
}

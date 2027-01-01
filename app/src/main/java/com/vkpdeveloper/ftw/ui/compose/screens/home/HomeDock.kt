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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.LaunchedEffect
import com.vkpdeveloper.ftw.tasks.TaskItem
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrain
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.assistant.DockFace
import com.vkpdeveloper.ftw.assistant.DockHandoff
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwLayout
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import androidx.compose.foundation.LocalIndication
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Shape
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import kotlin.math.abs

/** The surfaces of the home screen, in dock order. */
enum class HomeView(@DrawableRes val icon: Int, val label: String) {
    ESSENTIALS(R.drawable.ic_hi_essentials, "Home"),
    NOTIFICATIONS(R.drawable.ic_hi_notifications, "Notifications"),
    TASKS(R.drawable.ic_hi_tasks, "Tasks"),
    WIDGETS(R.drawable.ic_hi_widgets, "Widgets"),
    SETTINGS(R.drawable.ic_hi_settings, "Settings"),
}

/**
 * The dock's search pill turned into a field: on Tasks for a new task, and on a
 * Settings page that searches through the dock ([search]: one line, the
 * keyboard's search key). While it has focus ([typing]) the view button slides
 * away and the field takes the whole width, growing upward when a task wraps.
 * [editing] means the draft is an existing task being changed: the field takes
 * focus with the cursor at the end.
 *
 * [highlights] are the ranges of the draft read as a day or time, and
 * [whenLabel] says where the task will land ("Tomorrow, 9 pm"). It sits just
 * above the field with Keep as text, which [onKeepAsText] handles.
 */
class DockField(
    val draft: String,
    val placeholder: String,
    @DrawableRes val icon: Int,
    val enabled: Boolean,
    val typing: Boolean,
    val editing: Boolean,
    val onDraftChange: (String) -> Unit,
    val onTypingChange: (Boolean) -> Unit,
    val onSubmit: () -> Unit,
    val highlights: List<IntRange> = emptyList(),
    val whenLabel: String? = null,
    val onKeepAsText: () -> Unit = {},
    val search: Boolean = false,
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

/**
 * A home surface. Paper: [shape] clipped and filled with [paper], as before.
 * Glass: a liquid glass surface with [cornerRadius] (a pill when it is half
 * the height or more), content still clipped to [shape].
 */
@Composable
internal fun Modifier.homeSurface(
    shape: Shape = CircleShape,
    cornerRadius: Dp = 999.dp,
    tint: Color = Color.Unspecified,
    paper: Color = dockSurface(),
): Modifier =
    if (isGlass) glass(cornerRadius = cornerRadius, tint = tint).clip(shape)
    else clip(shape).background(paper)

/** Glass only: the press swell. Paper gets nothing. */
@Composable
internal fun Modifier.homePress(source: MutableInteractionSource): Modifier =
    if (isGlass) glassPress(source) else this

/** No ripple under Glass (the swell is the feedback); Paper keeps its own. */
@Composable
internal fun homeIndication() = if (isGlass) null else LocalIndication.current

internal val DOCK_GAP = 10.dp
internal val DOCK_SIDE_PADDING = FtwLayout.PageMargin

/** Search icon to label in the pill; the chat composer's text starts on the same line. */
internal val DOCK_ICON_GAP = 12.dp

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
    field: DockField? = null,
    views: List<HomeView> = HomeView.entries,
    onLongPress: (() -> Unit)? = null,
    onSearchLongPress: (() -> Unit)? = null,
) {
    // 0 = search pill + view circle, 1 = search circle + switcher pill.
    val progress = animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
        label = "homeDockMorph",
    )
    // 0 = field beside the view button, 1 = field alone across the dock.
    val typing = animateFloatAsState(
        targetValue = if (field?.typing == true) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
        label = "homeDockTyping",
    )

    // The assistant bar opens drawn as this dock, so it needs to know what the dock shows.
    val face = when {
        expanded || field?.typing == true -> null
        field != null -> DockFace(
            label = field.draft.ifBlank { field.placeholder },
            pillIcon = field.icon,
            viewIcon = current.icon,
        )
        else -> DockFace("Search", R.drawable.ic_hi_search, current.icon)
    }
    DisposableEffect(face) {
        DockHandoff.face = face
        onDispose { if (DockHandoff.face == face) DockHandoff.face = null }
    }
    // Hidden while the assistant bar stands in its place.
    val underBar by DockHandoff.barOverDock.collectAsState()
    val glass = isGlass
    val scope = rememberCoroutineScope()

    // All of these are read in layout and draw only, so the springs and the
    // keyboard's slide move the dock without recomposing it every frame.
    var dockWidth by remember { mutableStateOf(0.dp) }
    // The spring may overshoot; clamp so the circles never squash into ovals.
    val shape = { progress.value.coerceIn(0f, 1f) }
    val type = { typing.value.coerceIn(0f, 1f) }
    val wideWidth = { dockWidth - DOCK_HEIGHT - DOCK_GAP }
    // Typing hands the view button's width and the gap to the field.
    val switcherWidth = { lerp(lerp(DOCK_HEIGHT, wideWidth(), shape()), 0.dp, type()) }
    val searchWidth = { lerp(lerp(wideWidth(), DOCK_HEIGHT, shape()), dockWidth, type()) }
    val switcherShown by remember { derivedStateOf { typing.value < 1f } }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (underBar) 0f else 1f }
            .padding(horizontal = DOCK_SIDE_PADDING)
            .layout { measurable, constraints ->
                // Set before the content is measured, as the widths inside come from it.
                dockWidth = constraints.maxWidth.toDp()
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            },
    ) {
        Column {
            if (field != null) WhenLabel(label = field.whenLabel, onKeepAsText = field.onKeepAsText)
            // Bottom-aligned so a field that grows to more lines grows upward.
            Row(verticalAlignment = Alignment.Bottom) {
                if (field != null) {
                    FieldShape(
                        field = field,
                        progress = shape,
                        expanded = expanded,
                        // Laid out at least as wide as the resting pill, so the
                        // morph into the close circle clips the text, never re-wraps it.
                        layoutWidth = { maxOf(searchWidth(), wideWidth()) },
                        onClose = { onExpandedChange(false) },
                        modifier = Modifier.widthAtLayout(searchWidth),
                    )
                } else {
                    SearchShape(
                        progress = shape,
                        expanded = expanded,
                        onClick = { if (expanded) onExpandedChange(false) else onSearch() },
                        onLongClick = onSearchLongPress.takeIf { !expanded },
                        modifier = Modifier.widthAtLayout(searchWidth),
                    )
                }
                if (switcherShown) {
                    Spacer(Modifier.widthAtLayout { DOCK_GAP * (1f - type()) })
                    SwitcherShape(
                        current = current,
                        expanded = expanded,
                        progress = shape,
                        contentWidth = wideWidth,
                        onExpand = { onExpandedChange(true) },
                        // Glass lets the lens start its slide before the switcher closes.
                        onSelect = {
                            onSelect(it)
                            if (glass) scope.launch { delay(LENS_SETTLE_MS); onExpandedChange(false) } else onExpandedChange(false)
                        },
                        onSwipe = onSelect,
                        views = views,
                        onLongPress = onLongPress,
                        modifier = Modifier
                            .widthAtLayout(switcherWidth)
                            .graphicsLayer {
                                alpha = 1f - type()
                                scaleX = 1f - 0.3f * type()
                                scaleY = 1f - 0.3f * type()
                            },
                    )
                }
            }
        }
    }
}

/** Like `width`, but read at layout, so a width that changes every frame never recomposes. */
private fun Modifier.widthAtLayout(width: () -> Dp): Modifier = layout { measurable, constraints ->
    val px = width().roundToPx().coerceAtLeast(0)
    val placeable = measurable.measure(constraints.constrain(Constraints.fixedWidth(px)))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/**
 * Where a typed task will land, in a small filled pill above the field, with
 * a way out when a word was misread as a day.
 */
@Composable
private fun WhenLabel(label: String?, onKeepAsText: () -> Unit) {
    // Holds the last label so it can fade out with its text still showing.
    var shown by remember { mutableStateOf("") }
    if (label != null) shown = label
    val ink = FtwTheme.colors.primary
    val glass = isGlass
    val labelInk = if (glass) FtwTheme.colors.primary else FtwTheme.colors.primaryInverse
    val style = FtwTheme.typography.textSmallBold.let { it.copy(fontSize = it.fontSize * 0.8f) }
    AnimatedVisibility(
        visible = label != null,
        enter = fadeIn(tween(160)) + expandVertically(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMedium)),
        exit = fadeOut(tween(120)) + shrinkVertically(tween(160)),
    ) {
        Row(
            modifier = Modifier
                .padding(start = 8.dp, bottom = 10.dp)
                .homeSurface(paper = ink.copy(alpha = ink.alpha * 0.92f))
                .padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(text = shown, style = style, color = labelInk, maxLines = 1)
            FtwText(
                text = "Keep as text",
                style = style,
                color = labelInk.copy(alpha = 0.55f),
                maxLines = 1,
                modifier = Modifier
                    .clickable(onClickLabel = "Keep as text", role = Role.Button, onClick = onKeepAsText)
                    .padding(start = 12.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
            )
        }
    }
}

/** Search pill when collapsed; a close button once the switcher is open. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchShape(
    progress: () -> Float,
    expanded: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val press = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .homePress(press)
            .height(DOCK_HEIGHT)
            .homeSurface()
            .combinedClickable(
                interactionSource = press,
                indication = homeIndication(),
                onClickLabel = if (expanded) "Close" else "Search",
                role = Role.Button,
                onLongClickLabel = onLongClick?.let { "Capture" },
                onLongClick = onLongClick,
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
                            alpha = 1f - progress()
                            rotationZ = 90f * progress()
                        },
                )
                Icon(
                    painter = painterResource(R.drawable.ic_hi_close),
                    contentDescription = if (expanded) "Close" else null,
                    tint = FtwTheme.colors.primary.copy(alpha = 0.85f),
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            alpha = progress()
                            rotationZ = -90f * (1f - progress())
                        },
                )
            }
            Spacer(Modifier.width(DOCK_ICON_GAP))
            FtwText(
                text = "Search",
                style = searchLabelStyle(),
                maxLines = 1,
                modifier = Modifier.graphicsLayer {
                    alpha = 0.55f * (1f - progress())
                    // As FtwText's own alpha does.
                    clip = true
                },
            )
        }
    }
}

/**
 * The search pill as a field. A task grows a line at a time as it wraps (up
 * to [TASK_FIELD_MAX_LINES], then scrolls); a search stays one line. Either
 * turns into the same close button as search when the switcher opens.
 */
@Composable
private fun FieldShape(
    field: DockField,
    progress: () -> Float,
    expanded: Boolean,
    layoutWidth: () -> Dp,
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
    // Same size as the "Search" label it stands in for.
    val textStyle = searchLabelStyle().copy(color = FtwTheme.colors.primary)
    val iconStart = (DOCK_HEIGHT - SEARCH_ICON_SIZE) / 2
    // Held as a TextFieldValue so a draft set from outside (a task put in for
    // editing) lands with the cursor at its end rather than its start.
    var value by remember { mutableStateOf(TextFieldValue(field.draft, TextRange(field.draft.length))) }
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val highlight = FtwTheme.colors.primary.copy(alpha = 0.2f)
    if (value.text != field.draft) value = TextFieldValue(field.draft, TextRange(field.draft.length))
    LaunchedEffect(field.editing) {
        if (field.editing) focusRequester.requestFocus()
    }

    val press = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .homePress(press)
            .layout { measurable, constraints ->
                // The close circle is always dock height, however tall the draft.
                val px = lerp(grown, DOCK_HEIGHT, progress()).roundToPx()
                val placeable = measurable.measure(constraints.constrain(Constraints.fixedHeight(px)))
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
            .homeSurface(shape = RoundedCornerShape(DOCK_HEIGHT / 2), cornerRadius = DOCK_HEIGHT / 2)
            .clickable(
                interactionSource = press,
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
                    painter = painterResource(field.icon),
                    contentDescription = null,
                    tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            alpha = 1f - progress()
                            rotationZ = 90f * progress()
                        },
                )
                Icon(
                    painter = painterResource(R.drawable.ic_hi_close),
                    contentDescription = if (expanded) "Close" else null,
                    tint = FtwTheme.colors.primary.copy(alpha = 0.85f),
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            alpha = progress()
                            rotationZ = -90f * (1f - progress())
                        },
                )
            }
            Spacer(Modifier.width(DOCK_ICON_GAP))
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
                maxLines = if (field.search) 1 else TASK_FIELD_MAX_LINES,
                keyboardOptions = KeyboardOptions(
                    capitalization = if (field.search) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
                    imeAction = if (field.search) ImeAction.Search else ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { field.onSubmit() }, onSearch = { field.onSubmit() }),
                onTextLayout = { textLayout = it },
                modifier = Modifier
                    .widthAtLayout { layoutWidth() - iconStart - SEARCH_ICON_SIZE - DOCK_ICON_GAP - 20.dp }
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
                    .drawBehind {
                        val layout = textLayout ?: return@drawBehind
                        if (layout.layoutInput.text.text != field.draft) return@drawBehind
                        field.highlights.forEach { drawHighlight(layout, it, highlight) }
                    }
                    .graphicsLayer { alpha = 1f - progress() },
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

/** A soft rounded mark behind [range], one box per line it spans. */
private fun DrawScope.drawHighlight(layout: TextLayoutResult, range: IntRange, color: Color) {
    val end = range.last + 1
    if (range.first < 0 || end > layout.layoutInput.text.length || range.isEmpty()) return
    val padX = 4.dp.toPx()
    val padY = 1.dp.toPx()
    val firstLine = layout.getLineForOffset(range.first)
    val lastLine = layout.getLineForOffset(range.last)
    for (line in firstLine..lastLine) {
        val left = if (line == firstLine) layout.getHorizontalPosition(range.first, true) else layout.getLineLeft(line)
        val right = if (line == lastLine) layout.getHorizontalPosition(end, true) else layout.getLineRight(line)
        drawRoundRect(
            color = color,
            topLeft = Offset(left - padX, layout.getLineTop(line) + padY),
            size = Size(right - left + padX * 2, layout.getLineBottom(line) - layout.getLineTop(line) - padY * 2),
            cornerRadius = CornerRadius(6.dp.toPx()),
        )
    }
}

/** The search pill's label; search's field uses it too, so the two match when they swap. */
@Composable
internal fun searchLabelStyle(): TextStyle =
    FtwTheme.typography.textSmall.copy(fontSize = FtwTheme.typography.textSmall.fontSize * 0.9f)

private const val TASK_FIELD_MAX_LINES = 4
private val TASK_FIELD_VERTICAL_PADDING = 15.dp
internal val SEARCH_ICON_SIZE = 20.dp
private val SWITCHER_BUBBLE = 44.dp
// How far a sideways drag on the view button goes before it steps to the next view.
private val SWITCHER_SWIPE_STEP = 28.dp

/**
 * The view [by] places from [current] in [views]: 1 is the next, -1 the one
 * before. Null past either end, or when [current] isn't in [views].
 */
internal fun stepView(views: List<HomeView>, current: HomeView, by: Int): HomeView? {
    val at = views.indexOf(current)
    if (at < 0 || by == 0) return null
    return views.getOrNull(at + by)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SwitcherShape(
    current: HomeView,
    expanded: Boolean,
    progress: () -> Float,
    contentWidth: () -> Dp,
    onExpand: () -> Unit,
    onSelect: (HomeView) -> Unit,
    onSwipe: (HomeView) -> Unit,
    views: List<HomeView>,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val glass = isGlass
    val press = remember { MutableInteractionSource() }
    val stepPx = with(LocalDensity.current) { SWITCHER_SWIPE_STEP.toPx() }
    val latestCurrent by rememberUpdatedState(current)
    val latestViews by rememberUpdatedState(views)
    val latestSwipe by rememberUpdatedState(onSwipe)
    val next = stepView(views, current, 1)
    val previous = stepView(views, current, -1)
    val collapsedShown by remember(progress) { derivedStateOf { progress() < 1f } }
    val openShown by remember(progress) { derivedStateOf { progress() > 0f } }
    Box(
        modifier = modifier
            .homePress(press)
            .height(DOCK_HEIGHT)
            .homeSurface(),
        contentAlignment = Alignment.Center,
    ) {
        // Collapsed face: just the current view. Gone within the first third
        // so it never ghosts over the icons fading in.
        if (collapsedShown) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = (1f - progress() * 3f).coerceAtLeast(0f) }
                    .then(
                        if (expanded) Modifier
                        else Modifier
                            // Sideways on the button steps to the next or previous
                            // view in one gesture: left for the next, as a page turns.
                            .pointerInput(stepPx) {
                                var dragged = 0f
                                var stepped = false
                                detectHorizontalDragGestures(
                                    onDragStart = {
                                        dragged = 0f
                                        stepped = false
                                    },
                                    onHorizontalDrag = { change, amount ->
                                        change.consume()
                                        dragged += amount
                                        if (!stepped && abs(dragged) > stepPx) {
                                            stepped = true
                                            val to = stepView(latestViews, latestCurrent, if (dragged < 0f) 1 else -1)
                                            if (to != null) latestSwipe(to)
                                        }
                                    },
                                )
                            }
                            .combinedClickable(
                                interactionSource = press,
                                indication = homeIndication(),
                                onClickLabel = current.label,
                                role = Role.Button,
                                onLongClickLabel = onLongPress?.let { "Profiles" },
                                onLongClick = onLongPress,
                                onClick = onExpand,
                            )
                            .semantics {
                                customActions = listOfNotNull(
                                    next?.let { view -> CustomAccessibilityAction("Switch to ${view.label}") { onSwipe(view); true } },
                                    previous?.let { view -> CustomAccessibilityAction("Switch to ${view.label}") { onSwipe(view); true } },
                                )
                            },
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
        if (openShown) {
            val face = Modifier
                // `requiredWidth`, read at layout: wider than the pill, and centred on it.
                .layout { measurable, constraints ->
                    val px = contentWidth().roundToPx().coerceAtLeast(0)
                    val placeable = measurable.measure(constraints.copy(minWidth = px, maxWidth = px))
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
                .padding(horizontal = 4.dp)
                .graphicsLayer { alpha = ((progress() * 3f - 1f) / 2f).coerceIn(0f, 1f) }
            if (glass) {
                SwitcherLens(
                    index = views.indexOf(current).coerceAtLeast(0),
                    count = views.size,
                    rowWidth = { contentWidth() - 8.dp },
                    modifier = face,
                )
            }
            Row(
                modifier = face,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                views.forEach { view ->
                    SwitcherIcon(
                        icon = view.icon,
                        label = view.label,
                        selected = view == current,
                        enabled = expanded,
                        onClick = { onSelect(view) },
                    )
                }
            }
        }
    }
}

/**
 * One view in the open switcher, icon only. Its touch area is a full slot of
 * the pill, as tall as the dock, while the bubble stays [SWITCHER_BUBBLE].
 * [label] is what TalkBack reads.
 */
@Composable
private fun RowScope.SwitcherIcon(
    @DrawableRes icon: Int,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val selectedAlpha by animateFloatAsState(if (selected) 1f else 0f, tween(200), label = "switcherSelected")
    // Glass draws the selection as the sliding lens behind the row instead.
    val bubble = if (isGlass) Color.Transparent else dockSelected()
    val press = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .weight(1f)
            .height(DOCK_HEIGHT)
            .clickable(
                interactionSource = press,
                indication = null,
                enabled = enabled,
                onClickLabel = label,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .homePress(press)
                .size(SWITCHER_BUBBLE)
                .clip(CircleShape)
                .drawBehind { drawRect(bubble.copy(alpha = bubble.alpha * selectedAlpha)) },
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
}

private const val LENS_SETTLE_MS = 180L

/**
 * Glass only: the lighter lens pill behind the selected view. It springs to
 * the new item and stretches while it travels, wider the farther it still has
 * to go, then settles back to a circle. Placed to match the row's equal slots.
 */
@Composable
private fun SwitcherLens(index: Int, count: Int, rowWidth: () -> Dp, modifier: Modifier = Modifier) {
    // Springs in slots rather than dp, as the row's width is only known at
    // layout. A spring scales with its distance, so the motion is the same.
    val at by animateFloatAsState(
        targetValue = index.toFloat(),
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow),
        // About a tenth of a dp, which is where a spring in dp stops.
        visibilityThreshold = 0.001f,
        label = "switcherLens",
    )
    // Each view has an equal slot of the row, its bubble in the middle.
    val slot = { rowWidth() / count.coerceAtLeast(1) }
    val stretch = { minOf(slot() * abs(index - at) * 0.45f, 22.dp) }
    Box(modifier = modifier.height(SWITCHER_BUBBLE)) {
        Box(
            Modifier
                .layout { measurable, constraints ->
                    val x = slot() * at + (slot() - SWITCHER_BUBBLE) / 2
                    // Grows on the side it is heading to, so the leading edge leads.
                    val left = if (index < at) x - stretch() else x
                    val size = Constraints.fixed((SWITCHER_BUBBLE + stretch()).roundToPx(), SWITCHER_BUBBLE.roundToPx())
                    val placeable = measurable.measure(constraints.constrain(size))
                    layout(placeable.width, placeable.height) { placeable.placeRelative(left.roundToPx(), 0) }
                }
                .graphicsLayer { scaleY = 1f - (stretch() / 22.dp) * 0.08f }
                .glass(cornerRadius = SWITCHER_BUBBLE, tint = Color.White.copy(alpha = 0.16f)),
        )
    }
}

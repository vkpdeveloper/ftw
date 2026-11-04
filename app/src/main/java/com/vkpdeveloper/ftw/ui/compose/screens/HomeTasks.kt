package com.vkpdeveloper.ftw.ui.compose.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.Dp
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeEmptyState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.ui.compose.gesture.FtwGestures
import com.vkpdeveloper.ftw.ui.compose.gesture.ftwGestures
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SimpleTextField

/** Pending tasks read at full weight; finished ones recede but stay countable. */
private const val TASK_ALPHA_PENDING = 0.9f
private const val TASK_ALPHA_DONE = 0.35f

/** The "+ new task" affordance and the empty-state hint are quieter still. */
private const val TASK_ALPHA_HINT = 0.3f

/** How long the strike-through takes to sweep across a completed task. */
private const val STRIKE_SWEEP_MS = 340

/** A typed task grows into the list; a deleted one folds away before it goes. */
private const val TASK_ROW_MS = 220

private val STRIKE_THICKNESS = 1.5.dp

/** Each task renders in at most this many lines; the font shrinks to fit. */
private const val TASK_MAX_LINES = 2

/**
 * Autosizing floor, as a fraction of the base style size. Below this the text
 * would be smaller than the glance-bar labels, so we ellipsize instead.
 */
private const val TASK_MIN_SIZE_FRACTION = 0.6f

/** Autosizing step; 1sp is fine enough that the shrink is not noticeable. */
private val TASK_SIZE_STEP = 1.sp

/**
 * Home "tasks" mode: today's list, one row per task.
 *
 * Double tap toggles done (the row then dims and a line sweeps through it),
 * long press deletes. Single tap is deliberately unbound so a stray tap on the
 * list behaves like a tap on the home surface rather than mutating anything.
 *
 * The outer [Column] mirrors the habits-history block exactly (same padding,
 * arrangement and alignment) so switching home content doesn't shift the page.
 *
 * @param aiAvailable whether AI is connected. Only changes the composer's
 *   placeholder — the routing decision itself is [TaskInputClassifier]'s.
 * @param planning true while a description is being turned into tasks.
 */
@Composable
fun HomeTasksColumn(
    tasks: List<TaskItem>,
    modifier: Modifier = Modifier,
    bottomAligned: Boolean,
    horizontalAlignment: Alignment.Horizontal,
    textAlign: TextAlign,
    aiAvailable: Boolean,
    planning: Boolean,
    composing: Boolean,
    onComposingChange: (Boolean) -> Unit,
    onToggle: (TaskItem) -> Unit,
    onDelete: (TaskItem) -> Unit,
    onAdd: (String) -> Unit,
) {
    // `composing` is hoisted: while the field is up the home surface has to stop
    // treating swipes as navigation, and that decision belongs to the caller
    // that owns the root gesture handler.
    var draft by remember { mutableStateOf("") }

    val focusRequester = remember { FocusRequester() }
    val scrollState = rememberScrollState()
    // Reset per composing session: only a focus loss *after* the field has held
    // focus means the user dismissed it.
    var hasFocused by remember(composing) { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    // Dropping the field from composition doesn't reliably dismiss the IME, and
    // a keyboard left over a list with no field is the worst of both.
    LaunchedEffect(composing) {
        if (!composing) {
            focusManager.clearFocus(force = true)
            keyboard?.hide()
        }
    }

    fun openComposer() {
        // At the ceiling there is nowhere to put a new task, and the field is
        // hidden anyway — opening it would raise a keyboard over nothing.
        if (tasks.size >= TasksRepository.MAX_TASKS_PER_DAY) return
        // Re-entering while already composing must not clear what's been typed:
        // the composer sits inside the column that opens it, so a double tap
        // aimed at the field (e.g. to select a word) also reaches this handler.
        if (composing) return
        draft = ""
        onComposingChange(true)
    }

    fun submitDraft() {
        val text = draft.trim()
        if (text.isEmpty()) {
            // An empty submit is how the user says "done adding".
            onComposingChange(false)
            return
        }
        onAdd(text)
        draft = ""
    }

    // A description handed to the model closes the composer: the tasks it
    // produces are added directly, so leaving a focused, empty field up would
    // just be somewhere else for the next stray swipe to land.
    LaunchedEffect(planning) {
        if (planning) onComposingChange(false)
    }

    if (composing) {
        // Also closes when the field loses focus. The system consumes the first
        // back press to dismiss the keyboard without telling us, so relying on
        // BackHandler alone leaves a focusless field open and the clock hidden
        // until a second press.
        BackHandler { onComposingChange(false) }
        LaunchedEffect(Unit) { focusRequester.requestFocus() }
        // Focus alone only raises the keyboard; if the list is long enough to
        // overflow the shrunken column the field can still sit below the fold,
        // so scroll to the bottom (where the composer lives) once the IME inset
        // has actually been applied.
        val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
        LaunchedEffect(imeBottom, tasks.size) {
            if (imeBottom > 0) scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    Column(
        modifier = modifier
            // Keeps the composer above the keyboard: the column's height shrinks
            // by the IME inset, so centred or bottom-aligned content lifts with
            // it instead of being typed into blind behind the keyboard.
            .imePadding()
            .clipToBounds()
            // Only while composing. With many tasks the shrunken column can
            // overflow, and scrolling is the only way to reach the field — but a
            // permanently scrollable column would consume the vertical drags
            // that swipe-up-for-drawer relies on.
            .then(if (composing) Modifier.verticalScroll(scrollState) else Modifier),
        verticalArrangement = if (bottomAligned) Arrangement.Bottom else Arrangement.Center,
        horizontalAlignment = horizontalAlignment,
    ) {
        // Gestures live on this inner wrapper rather than the fillMaxSize
        // parent: the parent covers the whole screen, and binding taps there
        // would swallow every home tap outside the list.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .ftwGestures(FtwGestures(onDoubleClick = { openComposer() })),
            horizontalAlignment = horizontalAlignment,
        ) {
            if (tasks.isEmpty() && !composing) {
                FtwText(
                    text = stringResource(R.string.tasks_empty),
                    style = FtwTheme.typography.textMedium,
                    textAlign = textAlign,
                    alpha = TASK_ALPHA_HINT,
                    maxLines = 1,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }

            tasks.forEach { task ->
                // Keyed so a row keeps its identity (and therefore its strike
                // animation state) across the reload that follows every write.
                key(task.id) {
                    // Only rows that arrive while the composer is up grow in;
                    // the list home opens with is simply there. A long-pressed
                    // row folds away first and is deleted once it's gone.
                    val shown = remember {
                        MutableTransitionState(!composing).apply { targetState = true }
                    }
                    if (!shown.targetState && shown.isIdle) {
                        LaunchedEffect(Unit) { onDelete(task) }
                    }
                    AnimatedVisibility(
                        visibleState = shown,
                        enter = expandVertically(tween(TASK_ROW_MS), expandFrom = Alignment.Top) +
                            fadeIn(tween(TASK_ROW_MS)),
                        exit = shrinkVertically(tween(TASK_ROW_MS), shrinkTowards = Alignment.Top) +
                            fadeOut(tween(TASK_ROW_MS / 2)),
                    ) {
                        TaskRow(
                            task = task,
                            textAlign = textAlign,
                            touch = Modifier.ftwGestures(
                                FtwGestures(
                                    onDoubleClick = { onToggle(task) },
                                    onLongClick = {
                                        context.hapticTick()
                                        shown.targetState = false
                                    },
                                )
                            ),
                        )
                    }
                }
            }

            if (planning) {
                // Stands in for the composer while the model works, so the wait
                // is visible without keeping a focused field on screen.
                FtwText(
                    text = stringResource(R.string.tasks_planning),
                    style = FtwTheme.typography.textMedium,
                    textAlign = textAlign,
                    alpha = TASK_ALPHA_HINT,
                    maxLines = 1,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else if (tasks.size >= TasksRepository.MAX_TASKS_PER_DAY) {
                // The add affordance is replaced rather than merely disabled, so
                // the ceiling reads as a deliberate limit instead of a dead tap.
                FtwText(
                    text = stringResource(R.string.tasks_full, TasksRepository.MAX_TASKS_PER_DAY),
                    style = FtwTheme.typography.textSmall,
                    textAlign = textAlign,
                    alpha = TASK_ALPHA_HINT,
                    maxLines = 1,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else if (composing) {
                SimpleTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    // The placeholder is the only hint that describing a whole
                    // day is on offer, so it tracks what's actually available.
                    placeholder = stringResource(
                        if (aiAvailable) R.string.tasks_add_hint_ai else R.string.tasks_add_hint
                    ),
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                    onImeAction = { submitDraft() },
                    focusRequester = focusRequester,
                    onFocusChanged = { focused ->
                        // Losing focus means the keyboard went away (back press,
                        // a tap elsewhere): close rather than leave a dead field.
                        // Guarded on hasFocused, because the callback fires with
                        // false on first composition — before requestFocus has
                        // run — which would close the composer as it opens.
                        if (focused) hasFocused = true
                        else if (hasFocused) onComposingChange(false)
                    },
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                FtwText(
                    text = stringResource(R.string.tasks_add_row),
                    style = FtwTheme.typography.textMedium,
                    textAlign = textAlign,
                    alpha = TASK_ALPHA_HINT,
                    maxLines = 1,
                    modifier = Modifier
                        .padding(vertical = 8.dp)
                        .ftwGestures(
                            FtwGestures(
                                onClick = { openComposer() },
                                onDoubleClick = { openComposer() },
                            )
                        ),
                )
            }
        }
    }
}

/**
 * The Tasks view on home: today's tasks, centred like the other home lists.
 * Tapping a row or its checkbox marks the task done (or not); long-press
 * deletes it. New tasks are typed into the dock.
 *
 * Motion follows the rest of the app: rows rise in one after another when the
 * view opens, a new task springs up from below, a deleted one shrinks away
 * while the rows under it glide up, and the checkbox pops as it fills.
 */
@Composable
fun HomeTasksList(
    tasks: List<TaskItem>,
    planning: Boolean,
    topInset: Dp,
    bottomInset: Dp,
    onToggle: (TaskItem) -> Unit,
    onDelete: (TaskItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // Rows present when the view opens stagger in; later ones are new tasks.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { settled = true }

    Box(modifier = modifier.fillMaxSize().padding(top = topInset, bottom = bottomInset)) {
        AnimatedVisibility(
            visible = tasks.isEmpty() && !planning,
            enter = fadeIn(tween(220, delayMillis = 60)) + scaleIn(TASK_SPRING_SCALE, initialScale = 0.92f),
            exit = fadeOut(tween(120)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            HomeEmptyState(icon = R.drawable.ic_hi_tasks, title = "No tasks yet")
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize().fadingEdge()) {
            val rowMaxWidth = maxWidth - 48.dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    // At least the viewport tall, so a short list sits centred.
                    .heightIn(min = maxHeight)
                    .padding(horizontal = 24.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                tasks.forEachIndexed { index, task ->
                    key(task.id) {
                        val isNew = remember { settled }
                        val shown = remember { MutableTransitionState(false).apply { targetState = true } }
                        if (!shown.targetState && shown.isIdle) {
                            LaunchedEffect(Unit) { onDelete(task) }
                        }
                        val stagger = if (isNew) 0 else (index * TASK_STAGGER_MS).coerceAtMost(TASK_STAGGER_MAX_MS)
                        AnimatedVisibility(
                            visibleState = shown,
                            enter = if (isNew) {
                                expandVertically(TASK_SPRING_SIZE, expandFrom = Alignment.Top) +
                                    slideInVertically(TASK_SPRING_OFFSET) { it } +
                                    fadeIn(tween(200, delayMillis = 60))
                            } else {
                                slideInVertically(tween(360, stagger, FastOutSlowInEasing)) { it / 2 } +
                                    fadeIn(tween(260, stagger))
                            },
                            exit = scaleOut(tween(200), targetScale = 0.9f) +
                                fadeOut(tween(160)) +
                                shrinkVertically(TASK_SPRING_SIZE, shrinkTowards = Alignment.CenterVertically),
                        ) {
                            TaskCheckRow(
                                task = task,
                                maxWidth = rowMaxWidth,
                                onToggle = {
                                    context.hapticTick()
                                    onToggle(task)
                                },
                                onLongPress = {
                                    context.hapticTick()
                                    shown.targetState = false
                                },
                            )
                        }
                    }
                }
                AnimatedVisibility(
                    visible = planning,
                    enter = fadeIn(tween(200)) + expandVertically(TASK_SPRING_SIZE),
                    exit = fadeOut(tween(150)) + shrinkVertically(TASK_SPRING_SIZE),
                ) {
                    FtwText(
                        text = stringResource(R.string.tasks_planning),
                        style = FtwTheme.typography.textMedium,
                        textAlign = TextAlign.Center,
                        alpha = TASK_ALPHA_HINT,
                        maxLines = 1,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            }
        }
    }
}

private const val TASK_STAGGER_MS = 40
private const val TASK_STAGGER_MAX_MS = 240
private val TASK_SPRING_SIZE = spring(
    dampingRatio = 0.9f,
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = IntSize.VisibilityThreshold,
)
private val TASK_SPRING_OFFSET = spring(
    dampingRatio = 0.82f,
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = IntOffset.VisibilityThreshold,
)
private val TASK_SPRING_SCALE = spring<Float>(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)

private val CHECK_SIZE = 24.dp
private val CHECK_GAP = 14.dp

/**
 * A checkbox and the task beside it, centred as one. The whole row is the
 * tap target, so the box and the words both toggle. Text uses the app name
 * style so it matches every other list on home.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskCheckRow(
    task: TaskItem,
    maxWidth: Dp,
    onToggle: () -> Unit,
    onLongPress: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "taskPress",
    )
    val textAlpha by animateFloatAsState(
        targetValue = if (task.done) TASK_ALPHA_DONE else TASK_ALPHA_PENDING,
        animationSpec = tween(STRIKE_SWEEP_MS, easing = FastOutSlowInEasing),
        label = "taskAlpha",
    )
    val strikeProgress by animateFloatAsState(
        targetValue = if (task.done) 1f else 0f,
        animationSpec = tween(STRIKE_SWEEP_MS, easing = FastOutSlowInEasing),
        label = "taskStrike",
    )
    val strikeColor = FtwTheme.colors.primary.copy(alpha = textAlpha)
    val strikeWidthPx = with(LocalDensity.current) { STRIKE_THICKNESS.toPx() }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }

    val textMaxPx = with(LocalDensity.current) { (maxWidth - CHECK_SIZE - CHECK_GAP).roundToPx() }
    val style = rememberFittedStyle(task.text, FtwTheme.typography.appName, textMaxPx)

    Row(
        modifier = Modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Checkbox,
                onClickLabel = if (task.done) "Mark not done" else "Mark done",
                onClick = onToggle,
                onLongClickLabel = "Delete",
                onLongClick = onLongPress,
            )
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TaskCheck(done = task.done)
        Spacer(Modifier.width(CHECK_GAP))
        FtwText(
            text = task.text,
            style = style,
            textAlign = TextAlign.Start,
            maxLines = TASK_MAX_LINES,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { layout = it },
            modifier = Modifier
                .widthIn(max = maxWidth - CHECK_SIZE - CHECK_GAP)
                .graphicsLayer { alpha = textAlpha }
                .drawWithContent {
                    drawContent()
                    val result = layout ?: return@drawWithContent
                    if (strikeProgress <= 0f) return@drawWithContent
                    drawStrike(result, strikeProgress, strikeColor, strikeWidthPx)
                },
        )
    }
}

/**
 * Round checkbox. Checking it fills the ring from the centre with a little
 * overshoot, then draws the tick in; unchecking runs it back quickly.
 */
@Composable
private fun TaskCheck(done: Boolean) {
    val fill by animateFloatAsState(
        targetValue = if (done) 1f else 0f,
        animationSpec = if (done) spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMediumLow)
        else tween(160, easing = FastOutSlowInEasing),
        label = "checkFill",
    )
    val tick by animateFloatAsState(
        targetValue = if (done) 1f else 0f,
        animationSpec = if (done) tween(220, delayMillis = 90, easing = FastOutSlowInEasing) else tween(100),
        label = "checkTick",
    )
    val ink = FtwTheme.colors.primary
    val mark = FtwTheme.colors.primaryInverse
    val tickPath = remember { Path() }
    val tickPart = remember { Path() }
    val measure = remember { PathMeasure() }
    Canvas(modifier = Modifier.size(CHECK_SIZE)) {
        val radius = size.minDimension / 2f
        val ring = 1.5.dp.toPx()
        drawCircle(
            color = ink.copy(alpha = 0.45f * (1f - fill.coerceIn(0f, 1f))),
            radius = radius - ring / 2f,
            style = Stroke(ring),
        )
        if (fill > 0f) {
            drawCircle(color = ink.copy(alpha = 0.6f), radius = radius * fill.coerceAtMost(1.12f))
        }
        if (tick > 0f) {
            tickPath.reset()
            tickPath.moveTo(size.width * 0.29f, size.height * 0.52f)
            tickPath.lineTo(size.width * 0.44f, size.height * 0.66f)
            tickPath.lineTo(size.width * 0.72f, size.height * 0.37f)
            measure.setPath(tickPath, false)
            tickPart.reset()
            measure.getSegment(0f, measure.length * tick, tickPart, true)
            drawPath(
                path = tickPart,
                color = mark,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

/**
 * One task. Renders in at most [TASK_MAX_LINES] lines by shrinking the font
 * until it fits (see [rememberFittedStyle]) and draws its own strike-through
 * so the line can animate; [TextDecoration.LineThrough] can only be on or off.
 */
@Composable
private fun TaskRow(
    task: TaskItem,
    textAlign: TextAlign,
    touch: Modifier,
) {
    // A task already done when the row first composes renders fully struck
    // without replaying the sweep: animateFloatAsState seeds its animatable at
    // the initial target and skips the first update, so only later toggles
    // animate. This relies on the row being `key`ed by task id — without that,
    // recycling a row onto a different task would re-run the sweep.
    val strikeProgress by animateFloatAsState(
        targetValue = if (task.done) 1f else 0f,
        animationSpec = tween(durationMillis = STRIKE_SWEEP_MS, easing = FastOutSlowInEasing),
        label = "taskStrike",
    )

    val textAlpha = if (task.done) TASK_ALPHA_DONE else TASK_ALPHA_PENDING
    // Faded here rather than inherited: FtwText appends `Modifier.alpha(alpha)`
    // after the modifier we pass in, so the alpha layer is *inside* our
    // drawWithContent node and never touches the line we draw over it.
    val strikeColor = FtwTheme.colors.primary.copy(alpha = textAlpha)
    val strikeWidthPx = with(LocalDensity.current) { STRIKE_THICKNESS.toPx() }

    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .then(touch),
        horizontalAlignment = alignmentFor(textAlign),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val fitted = rememberFittedStyle(
                text = task.text,
                base = FtwTheme.typography.textMedium,
                maxWidthPx = constraints.maxWidth,
            )
            FtwText(
                text = task.text,
                style = fitted,
                textAlign = textAlign,
                alpha = textAlpha,
                maxLines = TASK_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { layout = it },
                modifier = Modifier
                    .align(boxAlignmentFor(textAlign))
                    .drawWithContent {
                        drawContent()
                        val result = layout ?: return@drawWithContent
                        if (strikeProgress <= 0f) return@drawWithContent
                        drawStrike(
                            layout = result,
                            progress = strikeProgress,
                            color = strikeColor,
                            thickness = strikeWidthPx,
                        )
                    },
            )
        }
    }
}

/**
 * Sweeps a single conceptual line across the whole wrapped text: the lines are
 * treated as one continuous run so a two-line task is struck left→right,
 * top line first, rather than both lines filling in together.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStrike(
    layout: TextLayoutResult,
    progress: Float,
    color: androidx.compose.ui.graphics.Color,
    thickness: Float,
) {
    val lineCount = layout.lineCount
    if (lineCount == 0) return
    val totalWidth = (0 until lineCount).sumOf { line ->
        (layout.getLineRight(line) - layout.getLineLeft(line)).toDouble()
    }.toFloat()
    if (totalWidth <= 0f) return

    var remaining = progress.coerceIn(0f, 1f) * totalWidth
    for (line in 0 until lineCount) {
        if (remaining <= 0f) return
        val left = layout.getLineLeft(line)
        val lineWidth = layout.getLineRight(line) - left
        if (lineWidth <= 0f) continue
        val drawn = minOf(remaining, lineWidth)
        // Vertical middle of this line, so the rule reads as a strike rather
        // than an underline on either line of a wrapped task.
        val y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
        drawLine(
            color = color,
            start = Offset(left, y),
            end = Offset(left + drawn, y),
            strokeWidth = thickness,
        )
        remaining -= drawn
    }
}

private fun boxAlignmentFor(textAlign: TextAlign): Alignment = when (textAlign) {
    TextAlign.Start -> Alignment.CenterStart
    TextAlign.End -> Alignment.CenterEnd
    else -> Alignment.Center
}

private fun alignmentFor(textAlign: TextAlign): Alignment.Horizontal = when (textAlign) {
    TextAlign.Start -> Alignment.Start
    TextAlign.End -> Alignment.End
    else -> Alignment.CenterHorizontally
}

/**
 * Picks the largest font size at which [text] still fits [maxWidthPx] within
 * [TASK_MAX_LINES], stepping down from the base size to
 * [TASK_MIN_SIZE_FRACTION] of it. Measuring off-screen with a [rememberTextMeasurer]
 * keeps this to one composition — the alternative (render, detect overflow,
 * recompose smaller) visibly reflows the list.
 *
 * If nothing in the range fits, the floor size is returned and the caller's
 * ellipsis takes over; truncating is only ever the last resort.
 */
@Composable
private fun rememberFittedStyle(
    text: String,
    base: TextStyle,
    maxWidthPx: Int,
): TextStyle {
    val measurer = rememberTextMeasurer()
    val baseSize = base.fontSize
    return remember(text, base, maxWidthPx) {
        if (maxWidthPx <= 0 || baseSize == TextUnit.Unspecified) return@remember base
        val floorSp = baseSize.value * TASK_MIN_SIZE_FRACTION
        var size = baseSize.value
        while (size > floorSp) {
            val candidate = base.copy(fontSize = size.sp)
            val fits = !measurer.measure(
                text = text,
                style = candidate,
                maxLines = TASK_MAX_LINES,
                overflow = TextOverflow.Clip,
                constraints = Constraints(maxWidth = maxWidthPx),
            ).hasVisualOverflow
            if (fits) return@remember candidate
            size -= TASK_SIZE_STEP.value
        }
        base.copy(fontSize = floorSp.sp)
    }
}

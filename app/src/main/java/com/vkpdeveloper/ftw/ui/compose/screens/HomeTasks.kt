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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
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
import androidx.compose.ui.unit.Dp
import com.vkpdeveloper.ftw.ui.compose.screens.home.FadingLine
import com.vkpdeveloper.ftw.ui.compose.screens.home.FocusPill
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
import androidx.compose.runtime.snapshotFlow
import android.text.format.DateFormat
import com.vkpdeveloper.ftw.tasks.TaskWhen
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.res.painterResource
import com.vkpdeveloper.ftw.habits.HabitOnHome
import com.vkpdeveloper.ftw.tasks.TaskDay
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockSurface
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.helper.rememberAnimationsOff
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.ui.compose.gesture.FtwGestures
import com.vkpdeveloper.ftw.ui.compose.gesture.GestureLabels
import com.vkpdeveloper.ftw.ui.compose.gesture.ftwGestures
import com.vkpdeveloper.ftw.ui.compose.screens.home.rememberPullPastEnds
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SimpleTextField
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.graphics.Color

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
    val glass = isGlass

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
                    // Called unconditionally: a conditional effect inside key{}
                    // shares the row's slots and can crash when it flips back.
                    val gone = !shown.targetState && shown.isIdle
                    LaunchedEffect(gone) { if (gone) onDelete(task) }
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
                                    labels = GestureLabels(
                                        doubleClick = if (task.done) "Mark not done" else "Mark done",
                                        longClick = "Delete",
                                    ),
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
                    modifier = if (glass) {
                        Modifier
                            .padding(vertical = 8.dp)
                            .glass(cornerRadius = 100.dp)
                            .padding(horizontal = 18.dp, vertical = 12.dp)
                    } else {
                        Modifier.padding(vertical = 8.dp)
                    },
                )
            } else if (glass) {
                val addSource = remember { MutableInteractionSource() }
                FtwText(
                    text = stringResource(R.string.tasks_add_row),
                    style = FtwTheme.typography.textMedium,
                    textAlign = textAlign,
                    alpha = 0.7f,
                    maxLines = 1,
                    modifier = Modifier
                        .padding(vertical = 8.dp)
                        .glassPress(addSource)
                        .glass(cornerRadius = 100.dp)
                        .clickable(interactionSource = addSource, indication = null, role = Role.Button) { openComposer() }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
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

/** Open tasks behind the current one sit a step back. */
private const val TASK_ALPHA_OPEN = 0.75f

/** The task whose text is in the dock field while it is being edited. */
private const val TASK_ALPHA_EDITING = 0.3f

/**
 * A task just checked stays where it is this long, so its tick and strike
 * play out before it folds into the Done group.
 */
private const val DONE_LINGER_MS = 650L

/** Rows and the Done line share this inset; the Now highlight fills it. */
private val ROW_INSET = 12.dp

/**
 * The Tasks view on home, the whole day on one page: the date, today's
 * habits as pills, then today's tasks anchored just above the dock so a new
 * task lands next to the field it was typed in.
 *
 * The first open task is the current one and is lifted quietly in place. A
 * checked task strikes through, then folds into a "Done N" line that opens
 * to show what's finished. Holding a task hands it to [onHold] (the sheet);
 * tasks in [leaving] shrink away and are passed to [onLeft] once gone, so
 * the caller can delete or move them after the motion.
 *
 * Tasks on later days sit in a "Later N" fold under Done, grouped by day.
 *
 * The list always scrolls, so it owns vertical drags: pulling up past its end
 * calls [onPullUpAtBottom] in place of home's swipe up.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeTasksList(
    tasks: List<TaskItem>,
    habits: List<HabitOnHome>,
    planning: Boolean,
    editingId: String?,
    leaving: Set<String>,
    topInset: Dp,
    bottomInset: Dp,
    onToggle: (TaskItem) -> Unit,
    onHold: (TaskItem) -> Unit,
    onLeft: (TaskItem) -> Unit,
    onHabitToggle: (HabitOnHome) -> Unit,
    later: List<Pair<String, List<TaskItem>>>,
    laterOpen: Boolean,
    onLaterOpenChange: (Boolean) -> Unit,
    onLaterToggle: (TaskItem, String) -> Unit,
    onLaterHold: (TaskItem, String) -> Unit,
    modifier: Modifier = Modifier,
    /** Other profiles' open tasks for today, by profile name. */
    others: List<Pair<String, List<TaskItem>>> = emptyList(),
    onOtherToggle: (TaskItem) -> Unit = {},
    onPullUpAtBottom: (() -> Unit)? = null,
    /** Whether AI can turn a described day into tasks; only changes the empty hint. */
    aiAvailable: Boolean = false,
    /** Starts deep mode. The Focus pill shows only when it is set. */
    onFocus: (() -> Unit)? = null,
    /** This week's focus total, shown for a moment after a session; [onFocusNoteGone] clears it. */
    focusNote: String? = null,
    onFocusNoteGone: () -> Unit = {},
) {
    val context = LocalContext.current
    val is24Hour = remember(context) { DateFormat.is24HourFormat(context) }
    val scroll = rememberScrollState()
    val pullUp = rememberPullPastEnds(scroll, onPullDown = null, onPullUp = onPullUpAtBottom)
    // Opening Later grows the list under the fold; follow it down while it
    // expands so the days come into view.
    LaunchedEffect(laterOpen) {
        if (!laterOpen) return@LaunchedEffect
        withTimeoutOrNull(700) {
            snapshotFlow { scroll.maxValue }.collect { scroll.scrollTo(it) }
        }
    }
    val scope = rememberCoroutineScope()
    // Rows present when the view opens stagger in; later ones are new tasks.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { settled = true }
    var lingering by remember { mutableStateOf(emptySet<String>()) }
    var doneExpanded by rememberSaveable { mutableStateOf(false) }
    // Today, checked each minute while home is in front and again on every return.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val day by produceState(TaskDay.today(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = TaskDay.today()
                delay(60_000)
            }
        }
    }

    val doneTasks = tasks.filter { it.done && it.id !in lingering }
    val nowId = tasks.firstOrNull { !it.done && it.id !in leaving }?.id
    var doneCount by remember { mutableIntStateOf(0) }
    if (doneTasks.isNotEmpty()) doneCount = doneTasks.size
    val laterCount = later.sumOf { it.second.size }
    val othersCount = others.sumOf { it.second.size }
    var othersOpen by rememberSaveable { mutableStateOf(false) }
    var laterShownCount by remember { mutableIntStateOf(0) }
    if (laterCount > 0) laterShownCount = laterCount

    val labelStyle = FtwTheme.typography.textSmallBold.let { it.copy(fontSize = it.fontSize * 0.75f) }

    // Checking off the last of today's tasks here is marked once a day: a soft
    // tap and "All done for today." Done elsewhere, it stays quiet.
    val prefs = remember(context) { com.vkpdeveloper.ftw.data.Prefs(context) }
    var allDoneDay by remember { mutableStateOf(prefs.tasksAllDoneDay) }
    var sawOpen by remember { mutableStateOf(false) }
    var allDoneJustNow by remember { mutableStateOf(false) }
    val animationsOff = rememberAnimationsOff()
    val anyOpen = tasks.any { !it.done }
    val allDone = tasks.isNotEmpty() && !anyOpen && lingering.isEmpty() && leaving.isEmpty() && !planning
    LaunchedEffect(anyOpen, allDone, day) {
        if (anyOpen) {
            sawOpen = true
        } else if (allDone && sawOpen && allDoneDay != day) {
            allDoneDay = day
            prefs.tasksAllDoneDay = day
            allDoneJustNow = true
            context.hapticTick()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(top = topInset, bottom = bottomInset)
            .padding(horizontal = 24.dp - ROW_INSET),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FtwText(
                text = remember(day) { dayLabel(day) },
                style = FtwTheme.typography.textSmall.let { it.copy(fontSize = it.fontSize * 0.85f) },
                alpha = 0.5f,
                maxLines = 1,
                modifier = Modifier.weight(1f).padding(horizontal = ROW_INSET),
            )
            if (onFocus != null) FocusPill(onClick = onFocus, modifier = Modifier.padding(end = ROW_INSET))
        }
        if (focusNote != null) {
            FadingLine(
                text = focusNote,
                onGone = onFocusNoteGone,
                modifier = Modifier.padding(horizontal = ROW_INSET),
            )
        }
        AnimatedVisibility(
            visible = habits.isNotEmpty(),
            enter = fadeIn(tween(200)) + expandVertically(TASK_SPRING_SIZE),
            exit = fadeOut(tween(150)) + shrinkVertically(TASK_SPRING_SIZE),
        ) {
            Column(modifier = Modifier.padding(horizontal = ROW_INSET)) {
                FtwText(
                    text = "Habits",
                    style = labelStyle,
                    alpha = 0.4f,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 22.dp, bottom = 10.dp),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    habits.forEach { habit ->
                        key(habit.definition.id) {
                            HabitPill(
                                item = habit,
                                onClick = {
                                    context.hapticTick()
                                    onHabitToggle(habit)
                                },
                            )
                        }
                    }
                }
            }
        }

        // Not BoxWithConstraints: its height changes on every frame of the
        // keyboard's slide, and that would recompose the whole list each time.
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .fadingEdge(),
        ) {
            // Qualified: inside the page Column the scoped overload would be picked.
            androidx.compose.animation.AnimatedVisibility(
                visible = tasks.isEmpty() && later.isEmpty() && others.isEmpty() && !planning,
                enter = fadeIn(tween(220, delayMillis = 60)) + scaleIn(TASK_SPRING_SCALE, initialScale = 0.92f),
                exit = fadeOut(tween(120)),
                modifier = Modifier.align(Alignment.Center),
            ) {
                HomeEmptyState(
                    icon = R.drawable.ic_hi_tasks,
                    title = "No tasks yet",
                    subtitle = stringResource(
                        if (aiAvailable) R.string.tasks_none_hint_ai else R.string.tasks_none_hint,
                        stringResource(R.string.tasks_example),
                    ),
                )
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = allDone && allDoneDay == day && !doneExpanded,
                enter = if (animationsOff) EnterTransition.None else fadeIn(tween(400, delayMillis = 120)),
                exit = if (animationsOff) ExitTransition.None else fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.Center),
            ) {
                HomeEmptyState(
                    icon = R.drawable.ic_hi_check_circle,
                    title = "All done for today.",
                    // Read out only as it happens, not each time the view opens.
                    modifier = if (allDoneJustNow) Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite } else Modifier,
                )
            }

            Column(
                modifier = Modifier
                    // verticalScroll passes the minimum height on, so a short
                    // list is still as tall as the viewport and sits on the dock.
                    .fillMaxSize()
                    .nestedScroll(pullUp)
                    .verticalScroll(scroll)
                    .padding(vertical = 24.dp),
                verticalArrangement = Arrangement.Bottom,
            ) {
                AnimatedVisibility(
                    visible = tasks.isNotEmpty() || planning,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(150)),
                ) {
                    FtwText(
                        text = "Tasks",
                        style = labelStyle,
                        alpha = 0.4f,
                        maxLines = 1,
                        modifier = Modifier.padding(start = ROW_INSET, bottom = 4.dp),
                    )
                }

                tasks.forEachIndexed { index, task ->
                    key(task.id) {
                        val open = !task.done || task.id in lingering
                        val visible = open && task.id !in leaving
                        val shown = remember { MutableTransitionState(false) }
                        shown.targetState = visible
                        // Only rows on screen as the view opens stagger in;
                        // anything that appears later springs in instead.
                        var staggered by remember { mutableStateOf(!settled && visible) }
                        if (staggered && shown.isIdle && shown.currentState) {
                            SideEffect { staggered = false }
                        }
                        // Gone once it has shrunk away, or when it was held from an expanded
                        // Done group that then closed, leaving nothing on screen to animate.
                        val gone = task.id in leaving && if (open) shown.isIdle && !shown.currentState else !doneExpanded
                        // Always called: a LaunchedEffect under an `if` here gets no group of its
                        // own, so its slots shift the row's and crash it once the `if` flips back.
                        LaunchedEffect(gone) { if (gone) onLeft(task) }
                        val stagger = (index * TASK_STAGGER_MS).coerceAtMost(TASK_STAGGER_MAX_MS)
                        AnimatedVisibility(
                            visibleState = shown,
                            enter = if (staggered) {
                                slideInVertically(tween(360, stagger, FastOutSlowInEasing)) { it / 2 } +
                                    fadeIn(tween(260, stagger))
                            } else {
                                expandVertically(TASK_SPRING_SIZE, expandFrom = Alignment.Top) +
                                    slideInVertically(TASK_SPRING_OFFSET) { it } +
                                    fadeIn(tween(200, delayMillis = 60))
                            },
                            exit = scaleOut(tween(200), targetScale = 0.9f) +
                                fadeOut(tween(160)) +
                                shrinkVertically(TASK_SPRING_SIZE, shrinkTowards = Alignment.CenterVertically),
                        ) {
                            TaskCheckRow(
                                task = task,
                                now = task.id == nowId,
                                editing = task.id == editingId,
                                time = task.time?.let { TaskWhen.time(it, is24Hour) },
                                onToggle = {
                                    context.hapticTick()
                                    if (!task.done) {
                                        lingering = lingering + task.id
                                        scope.launch {
                                            delay(DONE_LINGER_MS)
                                            lingering = lingering - task.id
                                        }
                                    }
                                    onToggle(task)
                                },
                                onLongPress = {
                                    context.hapticTick()
                                    onHold(task)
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
                        alpha = TASK_ALPHA_HINT,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = ROW_INSET, vertical = 8.dp),
                    )
                }

                AnimatedVisibility(
                    visible = doneTasks.isNotEmpty(),
                    enter = fadeIn(tween(200)) + expandVertically(TASK_SPRING_SIZE),
                    exit = fadeOut(tween(150)) + shrinkVertically(TASK_SPRING_SIZE),
                ) {
                    FoldToggle(
                        label = "Done $doneCount",
                        expanded = doneExpanded,
                        onClick = { doneExpanded = !doneExpanded },
                    )
                }

                AnimatedVisibility(
                    visible = doneExpanded && doneTasks.isNotEmpty(),
                    enter = expandVertically(TASK_SPRING_SIZE, expandFrom = Alignment.Top) + fadeIn(tween(200)),
                    exit = shrinkVertically(TASK_SPRING_SIZE, shrinkTowards = Alignment.Top) + fadeOut(tween(150)),
                ) {
                    Column {
                        tasks.forEach { task ->
                            key(task.id) {
                                val inDone = task.done && task.id !in lingering
                                val shown = remember { MutableTransitionState(inDone) }
                                shown.targetState = inDone && task.id !in leaving
                                val gone = task.id in leaving && inDone && shown.isIdle && !shown.currentState
                                LaunchedEffect(gone) { if (gone) onLeft(task) }
                                AnimatedVisibility(
                                    visibleState = shown,
                                    enter = expandVertically(TASK_SPRING_SIZE, expandFrom = Alignment.Top) +
                                        fadeIn(tween(200, delayMillis = 60)),
                                    exit = scaleOut(tween(200), targetScale = 0.9f) +
                                        fadeOut(tween(160)) +
                                        shrinkVertically(TASK_SPRING_SIZE, shrinkTowards = Alignment.CenterVertically),
                                ) {
                                    TaskCheckRow(
                                        task = task,
                                        now = false,
                                        editing = task.id == editingId,
                                        time = task.time?.let { TaskWhen.time(it, is24Hour) },
                                        onToggle = {
                                            context.hapticTick()
                                            onToggle(task)
                                        },
                                        onLongPress = {
                                            context.hapticTick()
                                            onHold(task)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = laterCount > 0,
                    enter = fadeIn(tween(200)) + expandVertically(TASK_SPRING_SIZE),
                    exit = fadeOut(tween(150)) + shrinkVertically(TASK_SPRING_SIZE),
                ) {
                    FoldToggle(
                        label = "Later $laterShownCount",
                        expanded = laterOpen,
                        onClick = { onLaterOpenChange(!laterOpen) },
                    )
                }

                AnimatedVisibility(
                    visible = laterOpen && laterCount > 0,
                    enter = expandVertically(TASK_SPRING_SIZE, expandFrom = Alignment.Top) + fadeIn(tween(200)),
                    exit = shrinkVertically(TASK_SPRING_SIZE, shrinkTowards = Alignment.Top) + fadeOut(tween(150)),
                ) {
                    // Dimmer than today's: in view, but not today's work.
                    Column(modifier = Modifier.graphicsLayer { alpha = LATER_ALPHA }) {
                        later.forEach { (date, dayTasks) ->
                            key(date) {
                                FtwText(
                                    text = remember(date, day) { TaskWhen.day(date, day) },
                                    style = labelStyle,
                                    alpha = 0.6f,
                                    maxLines = 1,
                                    modifier = Modifier.padding(start = FOLD_START, top = 14.dp, bottom = 2.dp),
                                )
                                dayTasks.forEach { task ->
                                    key(task.id) {
                                        TaskCheckRow(
                                            task = task,
                                            now = false,
                                            editing = task.id == editingId,
                                            time = task.time?.let { TaskWhen.time(it, is24Hour) },
                                            onToggle = {
                                                context.hapticTick()
                                                onLaterToggle(task, date)
                                            },
                                            onLongPress = {
                                                context.hapticTick()
                                                onLaterHold(task, date)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                OtherProfilesFold(
                    others = others,
                    count = othersCount,
                    open = othersOpen,
                    onOpenChange = { othersOpen = it },
                    labelStyle = labelStyle,
                    editingId = editingId,
                    is24Hour = is24Hour,
                    onToggle = { task ->
                        context.hapticTick()
                        onOtherToggle(task)
                    },
                )
            }
        }
    }
}

/** Other profiles' open tasks for today, closed by default and grouped by profile. */
@Composable
private fun OtherProfilesFold(
    others: List<Pair<String, List<TaskItem>>>,
    count: Int,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    labelStyle: TextStyle,
    editingId: String?,
    is24Hour: Boolean,
    onToggle: (TaskItem) -> Unit,
) {
    var shownCount by remember { mutableIntStateOf(0) }
    if (count > 0) shownCount = count
    Column {
        AnimatedVisibility(
            visible = count > 0,
            enter = fadeIn(tween(200)) + expandVertically(TASK_SPRING_SIZE),
            exit = fadeOut(tween(150)) + shrinkVertically(TASK_SPRING_SIZE),
        ) {
            FoldToggle(label = "Other profiles $shownCount", expanded = open, onClick = { onOpenChange(!open) })
        }
        AnimatedVisibility(
            visible = open && count > 0,
            enter = expandVertically(TASK_SPRING_SIZE, expandFrom = Alignment.Top) + fadeIn(tween(200)),
            exit = shrinkVertically(TASK_SPRING_SIZE, shrinkTowards = Alignment.Top) + fadeOut(tween(150)),
        ) {
            Column(modifier = Modifier.graphicsLayer { alpha = LATER_ALPHA }) {
                others.forEach { (name, profileTasks) ->
                    key(name) {
                        FtwText(
                            text = name,
                            style = labelStyle,
                            alpha = 0.6f,
                            maxLines = 1,
                            modifier = Modifier.padding(start = FOLD_START, top = 14.dp, bottom = 2.dp),
                        )
                        profileTasks.forEach { task ->
                            key(task.id) {
                                TaskCheckRow(
                                    task = task,
                                    now = false,
                                    editing = task.id == editingId,
                                    time = task.time?.let { TaskWhen.time(it, is24Hour) },
                                    onToggle = { onToggle(task) },
                                    onLongPress = {},
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** "Wednesday, 5 Nov" for an ISO task day. */
private fun dayLabel(isoDay: String): String {
    val date = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(isoDay) }.getOrNull() ?: return ""
    return SimpleDateFormat("EEEE, d MMM", Locale.getDefault()).format(date)
}

/** "Done 3" or "Later 2", with a chevron that turns as the fold opens and closes. */
@Composable
private fun FoldToggle(label: String, expanded: Boolean, onClick: () -> Unit) {
    val turn by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
        label = "doneChevron",
    )
    val style = FtwTheme.typography.textSmallBold.let { it.copy(fontSize = it.fontSize * 0.85f) }
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .then(if (isGlass) Modifier.glassPress(source, pressedScale = 1.04f) else Modifier)
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = source,
                indication = null,
                onClickLabel = if (expanded) "Hide $label" else "Show $label",
                role = Role.Button,
                onClick = onClick,
            )
            .padding(start = FOLD_START, end = ROW_INSET, top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FtwText(text = label, style = style, alpha = 0.45f, maxLines = 1)
        Spacer(Modifier.width(6.dp))
        Icon(
            painter = painterResource(R.drawable.ic_hi_chevron_down),
            contentDescription = null,
            tint = FtwTheme.colors.primary.copy(alpha = 0.45f),
            modifier = Modifier
                .size(16.dp)
                .graphicsLayer { rotationZ = turn },
        )
    }
}

/**
 * A habit scheduled today. Outlined until marked, then filled with the ink
 * colour; the fill blends in so the change reads as one motion.
 */
@Composable
private fun HabitPill(item: HabitOnHome, onClick: () -> Unit) {
    val done = item.display.isDoneToday
    val fill by animateFloatAsState(
        targetValue = if (done) 1f else 0f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "habitFill",
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "habitPress",
    )
    val ink = FtwTheme.colors.primary
    val style = FtwTheme.typography.textSmallBold.let { it.copy(fontSize = it.fontSize * 0.85f) }
    if (isGlass) {
        GlassHabitPill(item, done, fill, interaction, style, onClick)
        return
    }
    Box(
        modifier = Modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(CircleShape)
            // The same pixels as background and border, with the fade read at
            // draw so it does not recompose the pill every frame.
            .drawWithContent {
                drawRect(ink.copy(alpha = ink.alpha * fill))
                drawContent()
                val stroke = ceil(1.5.dp.toPx())
                drawRoundRect(
                    color = ink.copy(alpha = 0.28f * (1f - fill)),
                    topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = Size(size.width - stroke, size.height - stroke),
                    cornerRadius = CornerRadius((size.minDimension - stroke) / 2f),
                    style = Stroke(stroke),
                )
            }
            .toggleable(
                value = done,
                interactionSource = interaction,
                indication = null,
                role = Role.Checkbox,
                onValueChange = { onClick() },
            )
            .padding(horizontal = 15.dp, vertical = 9.dp),
    ) {
        HabitPillName(item.definition.name, style, fill = { fill })
    }
}

/** On its own because FtwText takes a plain colour: the fade recomposes the name, not the pill. */
@Composable
private fun HabitPillName(name: String, style: TextStyle, fill: () -> Float) {
    FtwText(
        text = name,
        style = style,
        color = lerp(FtwTheme.colors.primary.copy(alpha = 0.85f), FtwTheme.colors.primaryInverse, fill()),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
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
/** Fold lines and day headings start where task text does. */
private val FOLD_START = ROW_INSET + CHECK_SIZE + CHECK_GAP
private const val LATER_ALPHA = 0.7f

/**
 * A checkbox and the task beside it, left aligned so every box sits in one
 * column. The whole row is the tap target, so the box and the words both
 * toggle. Text is always the app name style at its own size (two lines, then
 * an ellipsis) so tasks read like every other list on home and follow the
 * font setting.
 *
 * [now] marks the current task: full ink on a soft surface, faded in and out
 * so the highlight glides from one row to the next as tasks are checked.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskCheckRow(
    task: TaskItem,
    now: Boolean,
    editing: Boolean,
    time: String?,
    onToggle: () -> Unit,
    onLongPress: () -> Unit,
) {
    val glass = isGlass
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) (if (glass) 1.03f else 0.96f) else 1f,
        animationSpec = if (glass) spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow)
        else spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "taskPress",
    )
    // Glass: checking or unchecking gives the row a small springy bounce.
    val pop = remember { Animatable(1f) }
    var lastDone by remember { mutableStateOf(task.done) }
    LaunchedEffect(task.done) {
        if (glass && task.done != lastDone) {
            pop.snapTo(1.045f)
            pop.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMediumLow))
        }
        lastDone = task.done
    }
    val textAlpha by animateFloatAsState(
        targetValue = when {
            editing -> TASK_ALPHA_EDITING
            task.done -> TASK_ALPHA_DONE
            now -> 1f
            else -> TASK_ALPHA_OPEN
        },
        animationSpec = tween(STRIKE_SWEEP_MS, easing = FastOutSlowInEasing),
        label = "taskAlpha",
    )
    val highlight by animateFloatAsState(
        targetValue = if (now) 1f else 0f,
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "taskNow",
    )
    val strikeProgress by animateFloatAsState(
        targetValue = if (task.done) 1f else 0f,
        animationSpec = tween(STRIKE_SWEEP_MS, easing = FastOutSlowInEasing),
        label = "taskStrike",
    )
    val ink = FtwTheme.colors.primary
    val density = LocalDensity.current
    val strikeWidthPx = with(density) { STRIKE_THICKNESS.toPx() }
    val style = FtwTheme.typography.appName
    // The box centres on the first line: cap height is about 0.7em, so the
    // middle of a capital sits 0.35em above the baseline.
    val capMiddlePx = with(density) { (style.fontSize.toPx() * 0.35f).roundToInt() }
    // On glass the current task sits in a lighter lens, so it reads brighter.
    val surface = if (glass) glassLensFill() else dockSurface()
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = pressScale * pop.value
                scaleY = pressScale * pop.value
            }
            .clip(RoundedCornerShape(18.dp))
            // Read at draw, like the strike's colour, so a fade does not
            // recompose the row every frame.
            .drawBehind { drawRect(surface.copy(alpha = surface.alpha * highlight)) }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Checkbox,
                onClickLabel = if (task.done) "Mark not done" else "Mark done",
                onClick = onToggle,
                onLongClickLabel = "Options",
                onLongClick = onLongPress,
            )
            .padding(horizontal = ROW_INSET, vertical = 10.dp),
    ) {
        Box(modifier = Modifier.alignBy { it.measuredHeight / 2 + capMiddlePx }) {
            TaskCheck(done = task.done)
        }
        Spacer(Modifier.width(CHECK_GAP))
        FtwText(
            text = task.text,
            style = style,
            textAlign = TextAlign.Start,
            maxLines = TASK_MAX_LINES,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { layout = it },
            modifier = Modifier
                .weight(1f)
                .alignBy(FirstBaseline)
                .graphicsLayer { alpha = textAlpha }
                .drawWithContent {
                    drawContent()
                    val result = layout ?: return@drawWithContent
                    if (strikeProgress <= 0f) return@drawWithContent
                    drawStrike(result, strikeProgress, ink.copy(alpha = textAlpha), strikeWidthPx)
                },
        )
        if (time != null) {
            FtwText(
                text = time,
                style = style.copy(fontSize = style.fontSize * 0.62f),
                maxLines = 1,
                modifier = Modifier
                    .padding(start = 10.dp)
                    .alignBy(FirstBaseline)
                    .graphicsLayer { alpha = textAlpha * 0.55f },
            )
        }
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
    val glass = isGlass
    // Glass: a ring straight on the wallpaper, like Paper's but brighter, that
    // swells with the fill's overshoot. A frosted dot per row read as a blob.
    val swell = if (glass) {
        Modifier.graphicsLayer {
            val swell = 1f + (fill - 1f).coerceIn(0f, 0.2f) * 1.6f
            scaleX = swell
            scaleY = swell
        }
    } else {
        Modifier
    }
    Canvas(modifier = swell.size(CHECK_SIZE)) {
        val radius = size.minDimension / 2f
        val ring = (if (glass) 1.75.dp else 1.5.dp).toPx()
        drawCircle(
            color = ink.copy(alpha = (if (glass) 0.75f else 0.45f) * (1f - fill.coerceIn(0f, 1f))),
            radius = radius - ring / 2f,
            style = Stroke(ring),
        )
        if (fill > 0f) {
            drawCircle(
                color = ink.copy(alpha = if (glass) 0.82f else 0.6f),
                radius = radius * fill.coerceAtMost(if (glass) 1f else 1.12f),
            )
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

/** The lighter lens fill that marks the current task on glass. */
@Composable
private fun glassLensFill(): Color =
    if (FtwTheme.colors.primaryInverse == Color.Black) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.55f)

/** A habit as a glass capsule: clear until marked, then it fills with ink and swells on press. */
@Composable
private fun GlassHabitPill(
    item: HabitOnHome,
    done: Boolean,
    fill: Float,
    interaction: MutableInteractionSource,
    style: TextStyle,
    onClick: () -> Unit,
) {
    val ink = FtwTheme.colors.primary
    val clear = if (FtwTheme.colors.primaryInverse == Color.Black) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.38f)
    Box(
        modifier = Modifier
            .glassPress(interaction)
            .glass(cornerRadius = 100.dp, tint = lerp(clear, ink.copy(alpha = 0.85f), fill))
            .toggleable(
                value = done,
                interactionSource = interaction,
                indication = null,
                role = Role.Checkbox,
                onValueChange = { onClick() },
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        FtwText(
            text = item.definition.name,
            style = style,
            color = lerp(ink.copy(alpha = 0.9f), FtwTheme.colors.primaryInverse, fill),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

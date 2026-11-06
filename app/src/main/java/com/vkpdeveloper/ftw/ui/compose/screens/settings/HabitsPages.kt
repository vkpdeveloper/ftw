package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import com.vkpdeveloper.ftw.habits.HabitCheckInEntity
import com.vkpdeveloper.ftw.habits.HabitDay
import com.vkpdeveloper.ftw.habits.HabitDayStatus
import com.vkpdeveloper.ftw.habits.HabitDefinition
import com.vkpdeveloper.ftw.habits.HabitLine
import com.vkpdeveloper.ftw.habits.HabitOverview
import com.vkpdeveloper.ftw.habits.HabitProgress
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.habits.statusOn
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

private const val SAVE_FAILED = "Couldn't save. Pick a storage folder in Setup first."
private const val HOME_FULL = "Up to ${HabitDefinition.MAX_ENABLED} can be on home."
private val DAY_LETTERS = listOf("M", "T", "W", "T", "F", "S", "S")

/** Bumps whenever a habit definition or any check-in changes, to reload a page. */
@Composable
private fun habitsVersion(): Int {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val listener: () -> Unit = { version++ }
        HabitsRegistry.listeners += listener
        onDispose { HabitsRegistry.listeners -= listener }
    }
    LaunchedEffect(Unit) {
        HabitsRepository(context.applicationContext).observeChangeTicks().drop(1).collect { version++ }
    }
    return version
}

// Notifications are asked for once a habit gets a reminder.
private const val REMINDERS_WHY = "So ftw can remind you when a habit isn't done by its time."

private fun daysCount(n: Int) = if (n == 1) "1 day" else "$n days"

// ------------------------------------------------------------------ list

@Composable
fun HabitsPage(onBack: () -> Unit, onNew: () -> Unit, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val version = habitsVersion()
    var items by remember { mutableStateOf<List<HabitOverview>?>(null) }
    LaunchedEffect(version) {
        items = withContext(Dispatchers.IO) { HabitsRepository(context.applicationContext).overview() }
    }
    SettingsPage(title = "Habits", onBack = onBack) {
        val all = items ?: return@SettingsPage
        if (all.isEmpty()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().padding(top = 120.dp, bottom = 32.dp),
            ) {
                FtwText(text = "No habits yet", style = FtwTheme.typography.textMedium)
                Spacer(Modifier.height(8.dp))
                FtwText(text = "Type one line, like", style = rowStyle(), color = dimColor())
                FtwText(text = "read 20 pages weekdays by 9pm", style = rowStyle(), textAlign = TextAlign.Center)
            }
            SettingsCard { NewHabitRow(onNew) }
            return@SettingsPage
        }
        val on = all.filter { it.definition.enabled }
        val off = all.filterNot { it.definition.enabled }
        if (on.isNotEmpty()) {
            SettingsCard(label = "On home") {
                on.forEach { item ->
                    SettingsItem(
                        title = item.definition.name,
                        subtitle = listSubtitle(item),
                        onClick = { onOpen(item.definition.id) },
                    ) {
                        WeekDots(item.lastWeek, Modifier.padding(start = 12.dp))
                        Chevron()
                    }
                }
            }
        }
        if (off.isNotEmpty()) {
            SettingsCard(label = "Off") {
                off.forEach { item ->
                    SettingsItem(
                        title = item.definition.name,
                        subtitle = listSubtitle(item),
                        titleColor = dimColor(),
                        onClick = { onOpen(item.definition.id) },
                    ) { Chevron() }
                }
            }
        }
        SettingsCard { NewHabitRow(onNew) }
        SettingsNote(
            if (on.size >= HabitDefinition.MAX_ENABLED) {
                "${on.size} of ${HabitDefinition.MAX_ENABLED} on home. New ones start off."
            } else {
                HOME_FULL
            },
        )
    }
}

private fun listSubtitle(item: HabitOverview): String {
    val days = item.definition.daysOfWeek
    val base = daysCount(item.display.doneDays)
    return if (days.size == 7) base else "$base · ${HabitLine.daysLabel(days).lowercase(Locale.US)}"
}

@Composable
private fun NewHabitRow(onClick: () -> Unit) {
    SettingsItem(title = "+  New habit", onClick = onClick)
}

// ------------------------------------------------------------------ new habit

private val SUGGESTIONS = listOf("weekdays", "by 9pm", "from tomorrow", "ask")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewHabitPage(onEnable: EnableCapability, onBack: () -> Unit, onAdded: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val today = remember { HabitDay.today() }
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    val parsed = remember(value.text) { HabitLine.parse(value.text, today) }
    var help by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var wishing by remember { mutableStateOf(false) }
    val aiOn = remember { com.vkpdeveloper.ftw.ai.AiGate.isOn(context) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    val existing = remember { HabitsRegistry.snapshot() }
    val nameProblem = when {
        parsed.name.isBlank() -> "Add a name"
        !HabitDefinition.isValidName(parsed.name) -> "Up to 24 letters"
        existing.any { it.name.equals(parsed.name, ignoreCase = true) } -> "Already a habit"
        else -> null
    }
    val valid = nameProblem == null && parsed.days.isNotEmpty()

    fun add() {
        if (!valid || saving) return
        saving = true
        val habit = HabitDefinition(
            name = parsed.name,
            startDate = parsed.startDate ?: today,
            // A full home means the new habit waits, off, until one is turned off.
            enabled = HabitsRegistry.enabledOrdered().size < HabitDefinition.MAX_ENABLED,
            daysOfWeek = parsed.days,
            askHowItWent = parsed.ask,
            doneBy = parsed.doneBy,
        )
        scope.launch {
            val ok = withContext(Dispatchers.IO) { HabitsRepository(context.applicationContext).save(habit) }
            saving = false
            if (!ok) {
                context.showToast(SAVE_FAILED)
                return@launch
            }
            if (habit.doneBy != null) onEnable(Capability.POST_NOTIFICATIONS, REMINDERS_WHY)
            onAdded()
        }
    }

    fun append(phrase: String) {
        val text = value.text.trimEnd()
        val next = if (text.isEmpty()) "$phrase " else "$text $phrase "
        value = TextFieldValue(next, TextRange(next.length))
    }

    val insets = settingsInsets()
    val ime = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    Column(modifier = Modifier.fillMaxSize().padding(bottom = max(ime, insets.calculateBottomPadding()))) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(top = insets.calculateTopPadding() + 34.dp, bottom = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { PageTitle("New habit", onBack) }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(raisedColor())
                        .clickable(onClickLabel = "What you can type", role = Role.Button) { help = true },
                ) {
                    FtwText(text = "?", style = rowStyle(), color = FtwTheme.colors.primary.copy(alpha = 0.7f))
                }
            }
            Spacer(Modifier.height(14.dp))
            HabitLineField(
                value = value,
                onValueChange = { value = it },
                rules = parsed.rules,
                onDone = ::add,
                modifier = Modifier.focusRequester(focus),
            )
            if (value.text.isNotBlank()) {
                SettingsCard {
                    PreviewRow("Name", nameProblem ?: parsed.name, warn = nameProblem != null)
                    PreviewRow(
                        "Days",
                        if (parsed.days.isEmpty()) "Pick a day" else HabitLine.daysLabel(parsed.days),
                        warn = parsed.days.isEmpty(),
                    )
                    parsed.doneBy?.let { PreviewRow("Remind if not done by", HabitLine.timeLabel(it)) }
                    PreviewRow("Starts", HabitLine.startLabel(parsed.startDate, today), dim = parsed.startDate == null)
                    if (parsed.ask) PreviewRow("Ask how it went", "Yes")
                }
            }
            Spacer(Modifier.height(12.dp))
            SolidButton("Add habit", enabled = valid, onClick = ::add)
            // N91: a sentence, not a line. With AI on, the model writes the line and the parser checks it.
            if (!valid && aiOn && com.vkpdeveloper.ftw.habits.HabitWish.looksLikeWish(value.text)) {
                Spacer(Modifier.height(8.dp))
                GhostButton(if (wishing) "Writing it..." else "Turn into a habit") {
                    if (wishing) return@GhostButton
                    wishing = true
                    scope.launch {
                        val line = com.vkpdeveloper.ftw.habits.HabitWish.line(context, value.text, today)
                        wishing = false
                        if (line == null) context.showToast("Couldn't make that a habit. Try fewer words.")
                        else value = TextFieldValue("$line ", TextRange(line.length + 1))
                    }
                }
            }
        }
        val suggestions = SUGGESTIONS.filter {
            when (it) {
                "weekdays" -> parsed.days.size == 7
                "by 9pm" -> parsed.doneBy == null
                "from tomorrow" -> parsed.startDate == null
                else -> !parsed.ask
            }
        }
        if (suggestions.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                suggestions.forEach { phrase -> FtwChip(phrase) { append(phrase) } }
            }
        }
    }
    if (help) HelpSheet(onDismiss = { help = false })
}

/** The one-line input. Recognised phrases get a rounded pill drawn behind them. */
@Composable
private fun HabitLineField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    rules: List<IntRange>,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val base = FtwTheme.typography.textMedium
    val style = base.copy(
        color = FtwTheme.colors.primary,
        fontSize = base.fontSize * 1.2f,
        lineHeight = base.fontSize * 1.2f * 1.5f,
        fontWeight = FontWeight.Medium,
    )
    val pill = FtwTheme.colors.primary.copy(alpha = 0.15f)
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        textStyle = style,
        cursorBrush = SolidColor(FtwTheme.colors.primary),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        onTextLayout = { layout = it },
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .padding(horizontal = 6.dp)
            .drawBehind { layout?.let { l -> rules.forEach { drawPill(l, it, pill) } } },
        decorationBox = { inner ->
            Box {
                if (value.text.isEmpty()) {
                    FtwText(text = "read 20 pages weekdays by 9pm", style = style, color = FtwTheme.colors.primary.copy(alpha = 0.3f))
                }
                inner()
            }
        },
    )
}

/** Rounded background behind [range], one piece per line it spans. */
private fun DrawScope.drawPill(layout: TextLayoutResult, range: IntRange, color: Color) {
    val length = layout.layoutInput.text.length
    val start = range.first.coerceIn(0, length)
    val end = (range.last + 1).coerceIn(0, length)
    if (start >= end) return
    val firstLine = layout.getLineForOffset(start)
    val lastLine = layout.getLineForOffset(end - 1)
    val text = layout.layoutInput.text
    // Pad into the neighbouring space, but only up to half of it less a
    // gap, so two phrases a space apart stay two pills.
    val gap = 5.dp.toPx()
    fun pad(spaceAt: Int): Float {
        if (text.getOrNull(spaceAt) != ' ') return 6.dp.toPx()
        return (layout.getBoundingBox(spaceAt).width / 2 - gap / 2).coerceIn(0f, 6.dp.toPx())
    }
    val padLeft = pad(start - 1)
    val padRight = pad(end)
    for (line in firstLine..lastLine) {
        val left = if (line == firstLine) layout.getHorizontalPosition(start, true) - padLeft else layout.getLineLeft(line) - 6.dp.toPx()
        val right = if (line == lastLine) layout.getBoundingBox(end - 1).right + padRight else layout.getLineRight(line)
        val top = layout.getLineTop(line)
        val bottom = layout.getLineBottom(line)
        val inset = (bottom - top) * 0.13f
        drawRoundRect(
            color = color,
            topLeft = Offset(left, top + inset),
            size = Size(right - left, bottom - top - inset * 2),
            cornerRadius = CornerRadius(9.dp.toPx()),
        )
    }
}

@Composable
private fun PreviewRow(label: String, value: String, dim: Boolean = false, warn: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        FtwText(text = label, style = rowStyle(), color = dimColor(), maxLines = 1, modifier = Modifier.weight(1f))
        FtwText(
            text = value,
            style = if (warn) rowStyle().copy(fontWeight = FontWeight.SemiBold) else rowStyle(),
            color = if (dim) dimColor() else FtwTheme.colors.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

private val HELP_ROWS = listOf(
    "every day, daily" to "Every day",
    "weekdays, weekends" to "Mon-Fri, Sat-Sun",
    "mon wed fri" to "Those days",
    "except sun" to "Every day but Sunday",
    "by 9pm, before 21:30" to "Reminder time",
    "from tomorrow, from 3 nov" to "Start date",
    "ask" to "Ask how it went",
    "\"quotes\"" to "Keep words in the name",
)

@Composable
private fun HelpSheet(onDismiss: () -> Unit) {
    FtwSheet(onDismiss = onDismiss, title = "What you can type") {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(cardColor())) {
            HELP_ROWS.forEach { (typed, meaning) ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    FtwText(
                        text = typed,
                        style = subStyle().copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.weight(1f),
                    )
                    FtwText(text = meaning, style = subStyle(), color = dimColor(), modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
        SheetText("Everything else is the name. Nothing leaves your phone.", Modifier.padding(top = 4.dp))
    }
}

// ------------------------------------------------------------------ habit page

private class HabitData(val habit: HabitDefinition, checkIns: List<HabitCheckInEntity>, val today: String) {
    val tapped = checkIns.filter { it.type == HabitCheckInEntity.TYPE_TAPPED }
    val tappedDates = tapped.map { it.date }.toSet()
    val firstDone = tappedDates.minOrNull()
    val display = HabitProgress.evaluate(habit, checkIns, today)
    val notes = tapped.filter { !it.note.isNullOrBlank() }.sortedByDescending { it.date }

    fun status(day: String) = habit.statusOn(day, tappedDates, firstDone, today)
}

@Composable
private fun rememberHabitData(habitId: String, onMissing: () -> Unit): HabitData? {
    val context = LocalContext.current
    val version = habitsVersion()
    var data by remember { mutableStateOf<HabitData?>(null) }
    LaunchedEffect(habitId, version) {
        val loaded = withContext(Dispatchers.IO) {
            HabitsRepository(context.applicationContext).history(habitId)?.let { (habit, checkIns) ->
                HabitData(habit, checkIns, HabitDay.today())
            }
        }
        if (loaded == null) onMissing() else data = loaded
    }
    return data
}

/** N90: why this habit slips, with AI on. Never on home. */
@Composable
private fun HabitPatterns(data: HabitData) {
    val context = LocalContext.current
    if (!com.vkpdeveloper.ftw.ai.AiGate.isOn(context)) return
    val lines by androidx.compose.runtime.produceState(emptyList<String>(), data) {
        value = withContext(Dispatchers.IO) {
            val coach = com.vkpdeveloper.ftw.habits.HabitCoach
            val owed = coach.owed(data::status, data.today)
            coach.patterns(owed, runCatching { coach.lateNights(context, data.today) }.getOrDefault(emptySet())) +
                listOfNotNull(runCatching { coach.notesLine(context, data.notes.map { it.note.orEmpty() }) }.getOrNull())
        }
    }
    if (lines.isEmpty()) return
    SettingsCard(label = "Patterns") { lines.forEach { SettingsItem(title = it) } }
}

private enum class HabitSheet { NAME, DAYS, REMINDER, DELETE }

@Composable
fun HabitPage(habitId: String, onEnable: EnableCapability, onBack: () -> Unit, onOpenHistory: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val data = rememberHabitData(habitId, onMissing = onBack)
    var sheet by remember { mutableStateOf<HabitSheet?>(null) }
    val habit = data?.habit

    fun update(next: HabitDefinition) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { HabitsRepository(context.applicationContext).save(next) }
            if (!ok) context.showToast(SAVE_FAILED)
        }
    }

    SettingsPage(title = habit?.name ?: "", onBack = onBack) {
        if (data == null || habit == null) return@SettingsPage
        Snapshot(data)
        GroupLabel("Last 5 weeks")
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(cardColor()).padding(horizontal = 14.dp, vertical = 12.dp)) {
            val today = data.today
            val monday = HabitDay.addDays(today, -(HabitDay.isoWeekday(today) - 1) - 28)
            DayGrid(
                days = (0 until 35).map { HabitDay.addDays(monday, it) },
                today = today,
                status = data::status,
                header = true,
                cellHeight = 30.dp,
            )
        }
        if (data.notes.isNotEmpty()) {
            SettingsCard(label = "Notes") {
                data.notes.take(5).forEach { NoteRow(noteLabel(it.date, data.today), it.note.orEmpty()) }
            }
        }
        HabitPatterns(data)
        data.firstDone?.let { first ->
            SettingsCard {
                NavRow("Full history", value = "Since ${monthLabel(first, data.today, short = true)}", onClick = onOpenHistory)
            }
        }
        SettingsCard(label = "Settings") {
            NavRow("Name", value = habit.name) { sheet = HabitSheet.NAME }
            NavRow("Days", value = HabitLine.daysLabel(habit.daysOfWeek)) { sheet = HabitSheet.DAYS }
            NavRow("Remind if not done by", value = habit.doneBy?.let(HabitLine::timeLabel) ?: "Off") { sheet = HabitSheet.REMINDER }
        }
        SettingsCard {
            SwitchRow("Ask how it went", habit.askHowItWent) { update(habit.copy(askHowItWent = it)) }
            SwitchRow("Show on home", habit.enabled) { on ->
                if (on && HabitsRegistry.enabledOrdered().size >= HabitDefinition.MAX_ENABLED) {
                    context.showToast(HOME_FULL)
                } else {
                    update(habit.copy(enabled = on))
                }
            }
        }
        SettingsCard {
            SettingsItem(title = "Delete habit", titleColor = dimColor(), onClick = { sheet = HabitSheet.DELETE })
        }
    }

    if (habit == null || data == null) return
    when (sheet) {
        HabitSheet.NAME -> EditValueSheet(
            title = "Name",
            initial = habit.name,
            onDismiss = { sheet = null },
            onSave = { name ->
                when {
                    !HabitDefinition.isValidName(name) -> context.showToast("Names are 1 to 24 letters.")
                    HabitsRegistry.snapshot().any { it.id != habit.id && it.name.equals(name, ignoreCase = true) } ->
                        context.showToast("There's already a habit called $name.")
                    else -> {
                        sheet = null
                        update(habit.copy(name = name))
                    }
                }
            },
        )
        HabitSheet.DAYS -> DaysSheet(
            initial = habit.daysOfWeek,
            onDismiss = { sheet = null },
            onSave = {
                sheet = null
                update(habit.copy(daysOfWeek = it))
            },
        )
        HabitSheet.REMINDER -> ReminderSheet(
            initial = habit.doneBy,
            onDismiss = { sheet = null },
            onSave = {
                sheet = null
                update(habit.copy(doneBy = it))
                if (it != null) onEnable(Capability.POST_NOTIFICATIONS, REMINDERS_WHY)
            },
        )
        HabitSheet.DELETE -> FtwSheet(onDismiss = { sheet = null }, title = "Delete ${habit.name}?") {
            val days = data.tapped.size
            if (days > 0) {
                SheetText(if (data.notes.isEmpty()) "Its ${daysCount(days)} go too." else "Its ${daysCount(days)} and notes go too.")
            }
            PopupButtons(ghost = "Cancel", solid = "Delete", danger = true, onGhost = { sheet = null }) {
                sheet = null
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { HabitsRepository(context.applicationContext).delete(habit.id) }
                    if (!ok) context.showToast(SAVE_FAILED)
                    // On success the registry change reloads this page, finds
                    // no habit and goes back to the list.
                }
            }
        }
        null -> Unit
    }
}

@Composable
private fun Snapshot(data: HabitData) {
    val habit = data.habit
    val display = data.display
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(cardColor()).padding(18.dp)) {
        FtwText(text = "Days done", style = subStyle(), color = dimColor())
        FtwText(text = display.doneDays.toString(), style = bigNumberStyle())
        val first = data.firstDone
        if (first == null) {
            val line = when {
                habit.startDate > data.today -> "Starts ${HabitLine.startLabel(habit.startDate, data.today)}."
                habit.enabled -> "Starts today. Mark it on home."
                else -> "Turn on Show on home to start."
            }
            FtwText(text = line, style = subStyle(), color = dimColor())
        } else {
            FtwText(
                text = "of ${display.elapsedDays} since ${HabitLine.dayMonthLabel(first)}",
                style = subStyle(),
                color = dimColor(),
            )
            Spacer(Modifier.height(12.dp))
            ProgressBar(
                fraction = if (display.elapsedDays == 0) 0f else display.doneDays.toFloat() / display.elapsedDays,
                height = 4.dp,
            )
        }
    }
}

@Composable
private fun NoteRow(label: String, note: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
        FtwText(text = label, style = subStyle(), color = FtwTheme.colors.primary.copy(alpha = 0.45f))
        Spacer(Modifier.height(3.dp))
        FtwText(text = note, style = rowStyle())
    }
}

/** "Today", a weekday within the last week, else "3 Nov". */
private fun noteLabel(date: String, today: String): String {
    val ago = HabitDay.daysBetween(date, today)
    return when {
        ago == 0 -> "Today"
        ago in 1..6 -> HabitLine.weekdayName(date).take(3)
        else -> HabitLine.dayMonthLabel(date)
    }
}

private val MONTH_NAMES = listOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
)

/** "Jun" or "June"; with the year when it isn't this year. */
private fun monthLabel(date: String, today: String, short: Boolean): String {
    val name = MONTH_NAMES[date.substring(5, 7).toInt() - 1].let { if (short) it.take(3) else it }
    return if (date.take(4) == today.take(4)) name else "$name ${date.take(4)}"
}

// ------------------------------------------------------------------ history

@Composable
fun HabitHistoryPage(habitId: String, onBack: () -> Unit) {
    val data = rememberHabitData(habitId, onMissing = onBack)
    SettingsPage(title = "History", onBack = onBack) {
        if (data == null) return@SettingsPage
        val today = data.today
        var month = today.take(7) + "-01"
        val last = (data.firstDone ?: today).take(7) + "-01"
        while (month >= last) {
            MonthBlock(month, data)
            month = HabitDay.parseAtNoon(month).apply { add(Calendar.MONTH, -1) }.let {
                "%04d-%02d-01".format(Locale.US, it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1)
            }
        }
    }
}

@Composable
private fun MonthBlock(first: String, data: HabitData) {
    val length = HabitDay.parseAtNoon(first).getActualMaximum(Calendar.DAY_OF_MONTH)
    val dates = (0 until length).map { HabitDay.addDays(first, it) }
    val statuses = dates.map(data::status)
    val done = statuses.count { it == HabitDayStatus.DONE }
    val owed = statuses.count { it == HabitDayStatus.DONE || it == HabitDayStatus.MISSED || it == HabitDayStatus.PENDING }
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 18.dp, bottom = 8.dp)) {
        FtwText(text = monthLabel(first, data.today, short = false), style = rowStyle(), modifier = Modifier.weight(1f))
        FtwText(text = "$done of $owed", style = rowStyle(), color = dimColor())
    }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(cardColor()).padding(horizontal = 14.dp, vertical = 12.dp)) {
        val lead = List<String?>(HabitDay.isoWeekday(first) - 1) { null }
        DayGrid(
            days = lead + dates.map { it.takeIf { d -> d <= data.today } },
            today = data.today,
            status = data::status,
            header = false,
            cellHeight = 24.dp,
        )
    }
}

// ------------------------------------------------------------------ dots

@Composable
private fun Dot(status: HabitDayStatus, size: Dp) {
    val ink = FtwTheme.colors.primary
    val base = Modifier.size(size).clip(CircleShape)
    val styled = when (status) {
        HabitDayStatus.DONE -> base.background(ink)
        HabitDayStatus.MISSED -> base.border(1.5.dp, ink.copy(alpha = 0.5f), CircleShape)
        HabitDayStatus.OFF -> base.background(ink.copy(alpha = 0.2f))
        HabitDayStatus.PENDING -> base.border(1.5.dp, ink.copy(alpha = 0.3f), CircleShape)
        HabitDayStatus.NONE -> base.background(ink.copy(alpha = 0.07f))
    }
    Box(styled)
}

@Composable
private fun WeekDots(statuses: List<HabitDayStatus>, modifier: Modifier = Modifier) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = modifier) {
        statuses.forEach { Dot(it, 7.dp) }
    }
}

/** Monday-first weeks of dots. A null day is a blank cell. */
@Composable
private fun DayGrid(
    days: List<String?>,
    today: String,
    status: (String) -> HabitDayStatus,
    header: Boolean,
    cellHeight: Dp,
) {
    Column {
        if (header) {
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                DAY_LETTERS.forEach {
                    FtwText(
                        text = it,
                        style = subStyle().copy(fontSize = subStyle().fontSize * 0.92f),
                        color = FtwTheme.colors.primary.copy(alpha = 0.35f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        val ring = FtwTheme.colors.primary.copy(alpha = 0.35f)
        days.chunked(7).forEach { week ->
            Row(Modifier.fillMaxWidth()) {
                (0 until 7).forEach { i ->
                    val day = week.getOrNull(i)
                    Box(Modifier.weight(1f).height(cellHeight), contentAlignment = Alignment.Center) {
                        if (day == today) Box(Modifier.size(cellHeight).border(1.dp, ring, CircleShape))
                        if (day != null) Dot(status(day), 9.dp)
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ sheets

private val DAY_PRESETS = listOf(
    "Every day" to HabitDefinition.ALL_DAYS,
    "Weekdays" to (1..5).toSet(),
    "Weekends" to setOf(6, 7),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DaysSheet(initial: Set<Int>, onDismiss: () -> Unit, onSave: (Set<Int>) -> Unit) {
    var days by remember { mutableStateOf(initial) }
    FtwSheet(onDismiss = onDismiss, title = "Days") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DAY_PRESETS.forEach { (label, set) -> FtwChip(label, days == set) { days = set } }
        }
        Row(modifier = Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DAY_LETTERS.forEachIndexed { i, letter ->
                val day = i + 1
                FtwChip(letter, day in days, Modifier.weight(1f)) {
                    days = if (day in days) days - day else days + day
                }
            }
        }
        SolidButton("Save", modifier = Modifier.padding(top = 18.dp), enabled = days.isNotEmpty()) { onSave(days) }
    }
}

private val REMINDER_PRESETS = listOf("8 am" to "08:00", "12 pm" to "12:00", "6 pm" to "18:00", "9 pm" to "21:00")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReminderSheet(initial: String?, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    var time by remember { mutableStateOf(initial) }
    // Typing a time opens under the chips; a preset or Off closes it again.
    var picking by remember { mutableStateOf(initial != null && REMINDER_PRESETS.none { it.second == initial }) }
    FtwSheet(onDismiss = onDismiss, title = "Remind if not done by") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FtwChip("Off", !picking && time == null) {
                time = null
                picking = false
            }
            REMINDER_PRESETS.forEach { (label, value) ->
                FtwChip(label, !picking && time == value) {
                    time = value
                    picking = false
                }
            }
            FtwChip("Pick time", picking) {
                if (time == null) time = "21:00"
                picking = true
            }
        }
        time?.takeIf { picking }?.let { TimeInput(it) { typed -> time = typed } }
        SheetText("Only if it isn't marked by then.", Modifier.padding(top = 4.dp))
        SolidButton("Save", modifier = Modifier.padding(top = 12.dp)) { onSave(time) }
    }
}

/** Asked on home after marking a habit that has "Ask how it went" on. */
@Composable
fun HabitNoteSheet(habitName: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val style = rowStyle().copy(color = FtwTheme.colors.primary)
    FtwSheet(onDismiss = onDismiss, title = "$habitName, done") {
        BasicTextField(
            value = text,
            onValueChange = { text = it },
            textStyle = style,
            cursorBrush = SolidColor(FtwTheme.colors.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(cardColor())
                .padding(16.dp)
                .focusRequester(focus),
            decorationBox = { inner ->
                Box {
                    if (text.isEmpty()) FtwText(text = "How did it go?", style = style, color = dimColor())
                    inner()
                }
            },
        )
        PopupButtons(ghost = "Skip", solid = "Save", solidEnabled = text.isNotBlank(), onGhost = onDismiss) { onSave(text) }
    }
}

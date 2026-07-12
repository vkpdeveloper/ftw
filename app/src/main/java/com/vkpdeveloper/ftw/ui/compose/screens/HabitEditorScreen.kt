package com.vkpdeveloper.ftw.ui.compose.screens

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.habits.HabitDay
import com.vkpdeveloper.ftw.habits.HabitDefinition
import com.vkpdeveloper.ftw.habits.HabitReminderScheduler
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SimpleTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

@Composable
fun HabitEditorScreen(
    habitId: String?,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isoFmt = remember {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }
    }
    val existing = remember(habitId) {
        habitId?.let { id -> HabitsRegistry.snapshot().firstOrNull { it.id == id } }
    }

    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var startDate by remember {
        mutableStateOf(existing?.startDate?.takeIf { it.isNotBlank() } ?: HabitDay.today())
    }
    var enabled by remember { mutableStateOf(existing?.enabled ?: true) }
    var daysOfWeek by remember {
        mutableStateOf(existing?.daysOfWeek ?: HabitDefinition.ALL_DAYS)
    }
    var askHowItWent by remember { mutableStateOf(existing?.askHowItWent ?: false) }
    var doneBy by remember { mutableStateOf(existing?.doneBy) }
    var message by remember { mutableStateOf<String?>(null) }


    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp),
    ) {
        // Header
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            FtwText(
                text = "EDIT HABIT",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clickable {
                        saveHabit(
                            context = context,
                            existing = existing,
                            nameInput = name,
                            startDate = startDate,
                            wantEnabled = enabled,
                            daysOfWeek = daysOfWeek,
                            askHowItWent = askHowItWent,
                            doneBy = doneBy,
                            onMessage = { message = it },
                            onDone = onDone,
                        )
                    }
                    .padding(8.dp),
            ) {
                FtwText(text = "SAVE", style = FtwTheme.typography.textSmallBold)
            }
            if (existing != null) {
                Box(
                    modifier = Modifier
                        .clickable {
                            scope.launch {
                                val next = HabitsRegistry.snapshot().filterNot { it.id == existing.id }
                                withContext(Dispatchers.IO) {
                                    HabitsRegistry.replaceAll(context, next)
                                    // Clear derived state while retaining check-in history.
                                    runCatching {
                                        HabitsRepository(context.applicationContext)
                                            .clearHabitRuntime(existing.id)
                                    }
                                    runCatching {
                                        HabitReminderScheduler.cancel(context, existing.id)
                                    }
                                }
                                onDone()
                            }
                        }
                        .padding(8.dp),
                ) {
                    FtwText(
                        text = "DELETE",
                        style = FtwTheme.typography.textSmallBold,
                        color = FtwTheme.colors.primaryTrans80,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
        FtwText(text = "NAME", style = FtwTheme.typography.textSmallBold)
        Spacer(modifier = Modifier.height(8.dp))
        SimpleTextField(
            value = name,
            onValueChange = { name = it.take(24) },
            placeholder = "meditate",
            keyboardType = KeyboardType.Text,
        )
        Spacer(modifier = Modifier.height(4.dp))
        FtwText(
            text = "single word, lowercase, up to 24 characters",
            style = FtwTheme.typography.textSmall,
            alpha = 0.6f,
            color = FtwTheme.colors.primaryTrans80,
        )

        Spacer(modifier = Modifier.height(24.dp))
        FtwText(text = "START DATE", style = FtwTheme.typography.textSmallBold)
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    showDatePicker(
                        context = context,
                        currentDate = startDate,
                        isoFmt = isoFmt,
                        isExisting = existing != null,
                        onPicked = { startDate = it },
                    )
                }
                .padding(12.dp),
        ) {
            FtwText(text = startDate, style = FtwTheme.typography.textSmall)
        }
        Spacer(modifier = Modifier.height(4.dp))
        FtwText(
            text = "today or later",
            style = FtwTheme.typography.textSmall,
            alpha = 0.6f,
            color = FtwTheme.colors.primaryTrans80,
        )

        Spacer(modifier = Modifier.height(24.dp))
        FtwText(text = "DAYS", style = FtwTheme.typography.textSmallBold)
        Spacer(modifier = Modifier.height(8.dp))
        DaysOfWeekRow(
            selected = daysOfWeek,
            onToggle = { day ->
                val next = if (day in daysOfWeek) daysOfWeek - day else daysOfWeek + day
                if (next.isNotEmpty()) daysOfWeek = next
            },
        )
        Spacer(modifier = Modifier.height(4.dp))
        FtwText(
            text = "tap to toggle. off-days are hidden on home and don't count toward the cycle.",
            style = FtwTheme.typography.textSmall,
            alpha = 0.6f,
            color = FtwTheme.colors.primaryTrans80,
        )

        Spacer(modifier = Modifier.height(24.dp))
        FtwText(text = "MUST BE DONE BEFORE", style = FtwTheme.typography.textSmallBold)
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clickable {
                        showTimePicker(
                            context = context,
                            current = doneBy,
                            onPicked = { doneBy = it },
                        )
                    }
                    .padding(12.dp),
            ) {
                FtwText(
                    text = doneBy ?: "no deadline",
                    style = FtwTheme.typography.textSmall,
                    alpha = if (doneBy == null) 0.5f else 1f,
                )
            }
            if (doneBy != null) {
                Box(
                    modifier = Modifier
                        .clickable { doneBy = null }
                        .padding(8.dp),
                ) {
                    FtwText(
                        text = "CLEAR",
                        style = FtwTheme.typography.textSmallBold,
                        color = FtwTheme.colors.primaryTrans80,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        FtwText(
            text = "if not done by this time, you'll get a gentle reminder",
            style = FtwTheme.typography.textSmall,
            alpha = 0.6f,
            color = FtwTheme.colors.primaryTrans80,
        )

        Spacer(modifier = Modifier.height(24.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                FtwText(
                    text = "How did it go?",
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans80,
                )
                FtwText(
                    text = "ask for a short note after marking done. can't be turned off later.",
                    style = FtwTheme.typography.textSmall,
                    alpha = 0.6f,
                    color = FtwTheme.colors.primaryTrans80,
                )
            }
            Switch(
                checked = askHowItWent,
                onCheckedChange = { want ->
                    // Enable-only: once committed on an existing habit it stays on.
                    if (existing?.askHowItWent == true && !want) {
                        context.showToast("\"How did it go?\" can't be turned off once enabled")
                    } else {
                        askHowItWent = want
                    }
                },
            )
        }

        Spacer(modifier = Modifier.height(24.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            FtwText(
                text = "Show on home",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }

        message?.let {
            Spacer(modifier = Modifier.height(8.dp))
            FtwText(
                text = it,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
            )
        }
    }
}

@Composable
private fun DaysOfWeekRow(
    selected: Set<Int>,
    onToggle: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((iso, label) in DAY_LABELS) {
            val isOn = iso in selected
            Box(
                modifier = Modifier
                    .clickable { onToggle(iso) }
                    .padding(horizontal = 6.dp, vertical = 8.dp),
            ) {
                if (isOn) {
                    FtwText(
                        text = label,
                        style = FtwTheme.typography.textSmallBold,
                    )
                } else {
                    FtwText(
                        text = label,
                        style = FtwTheme.typography.textSmall,
                        alpha = 0.4f,
                        color = FtwTheme.colors.primaryTrans80,
                    )
                }
            }
        }
    }
}

private val DAY_LABELS: List<Pair<Int, String>> = listOf(
    1 to "mon",
    2 to "tue",
    3 to "wed",
    4 to "thu",
    5 to "fri",
    6 to "sat",
    7 to "sun",
)

private fun showDatePicker(
    context: android.content.Context,
    currentDate: String,
    isoFmt: SimpleDateFormat,
    isExisting: Boolean,
    onPicked: (String) -> Unit,
) {
    val today = HabitDay.today()
    val canEdit = !isExisting || currentDate >= today
    if (!canEdit) {
        context.showToast("Start date can't be changed once it has passed")
        return
    }
    val cal = Calendar.getInstance().apply {
        time = isoFmt.parse(currentDate) ?: time
    }
    val dlg = DatePickerDialog(
        context,
        { _, year, month, day ->
            cal.set(Calendar.YEAR, year)
            cal.set(Calendar.MONTH, month)
            cal.set(Calendar.DAY_OF_MONTH, day)
            val picked = isoFmt.format(cal.time)
            if (picked < today) {
                context.showToast("Start date must be today or later")
                return@DatePickerDialog
            }
            onPicked(picked)
        },
        cal.get(Calendar.YEAR),
        cal.get(Calendar.MONTH),
        cal.get(Calendar.DAY_OF_MONTH),
    )
    val todayCal = Calendar.getInstance().apply {
        time = isoFmt.parse(today) ?: time
    }
    dlg.datePicker.minDate = todayCal.timeInMillis
    dlg.show()
}

private fun showTimePicker(
    context: android.content.Context,
    current: String?,
    onPicked: (String) -> Unit,
) {
    val parts = current?.split(":")?.mapNotNull { it.toIntOrNull() }
    val hour = parts?.getOrNull(0) ?: 21
    val minute = parts?.getOrNull(1) ?: 0
    TimePickerDialog(
        context,
        { _, h, m -> onPicked("%02d:%02d".format(h, m)) },
        hour,
        minute,
        true,
    ).show()
}

private fun saveHabit(
    context: android.content.Context,
    existing: HabitDefinition?,
    nameInput: String,
    startDate: String,
    wantEnabled: Boolean,
    daysOfWeek: Set<Int>,
    askHowItWent: Boolean,
    doneBy: String?,
    onMessage: (String) -> Unit,
    onDone: () -> Unit,
) {
    val name = nameInput.trim().lowercase(Locale.US)
    if (!HabitDefinition.isValidName(name)) {
        onMessage("name must be a single lowercase word")
        return
    }
    if (!HabitDefinition.isValidDate(startDate)) {
        onMessage("pick a start date")
        return
    }
    if (!HabitDefinition.isValidDaysOfWeek(daysOfWeek)) {
        onMessage("pick at least one day")
        return
    }
    val current = HabitsRegistry.snapshot()
    if (current.any { it.id != existing?.id && it.name.equals(name, ignoreCase = true) }) {
        onMessage("a habit named \"$name\" already exists")
        return
    }
    if (wantEnabled) {
        val others = current.count { it.id != existing?.id && it.enabled }
        if (others >= HabitDefinition.MAX_ENABLED) {
            onMessage("max ${HabitDefinition.MAX_ENABLED} active. disable one first.")
            return
        }
    }
    if (doneBy != null && !HabitDefinition.isValidDoneBy(doneBy)) {
        onMessage("pick a valid deadline time")
        return
    }
    val id = existing?.id ?: UUID.randomUUID().toString()
    val order = existing?.order ?: current.size
    val next = HabitDefinition(
        id = id,
        name = name,
        startDate = startDate,
        enabled = wantEnabled,
        order = order,
        daysOfWeek = daysOfWeek,
        // Enable-only: never let a save flip it back off once persisted.
        askHowItWent = askHowItWent || existing?.askHowItWent == true,
        doneBy = doneBy,
    )
    val nextList = if (existing != null) {
        current.map { if (it.id == id) next else it }
    } else {
        current + next
    }
    // Recompute derived cycle state under the new schedule while preserving
    // the user's existing check-in history.
    val scheduleChanged = existing != null && existing.daysOfWeek != daysOfWeek
    kotlinx.coroutines.MainScope().launch {
        val ok = withContext(Dispatchers.IO) {
            val saved = HabitsRegistry.replaceAll(context, nextList)
            if (saved && scheduleChanged) {
                runCatching {
                    HabitsRepository(context.applicationContext).resetRuntime(id)
                }
            }
            if (saved) {
                runCatching { HabitReminderScheduler.schedule(context, next) }
            }
            saved
        }
        if (ok) onDone()
        else onMessage("save failed — set FTW Root in Settings first")
    }
}

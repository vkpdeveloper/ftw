package com.vkpdeveloper.ftw.ui.compose.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.habits.HabitDefinition
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun HabitsListScreen(
    onAddHabit: () -> Unit,
    onEditHabit: (habitId: String) -> Unit,
    onViewHistory: (habitId: String) -> Unit = {},
) {
    val context = LocalContext.current
    var habits by remember { mutableStateOf(HabitsRegistry.snapshot()) }
    var showInlineNote by remember { mutableStateOf(false) }

    // Subscribe to registry updates
    DisposableEffect(Unit) {
        val listener: () -> Unit = { habits = HabitsRegistry.snapshot() }
        HabitsRegistry.listeners.add(listener)
        onDispose { HabitsRegistry.listeners.remove(listener) }
    }

    LaunchedEffect(Unit) {
        HabitsRegistry.reload(context)
        habits = HabitsRegistry.snapshot()
    }

    val enabledCount = habits.count { it.enabled }
    val showInline = showInlineNote || enabledCount >= HabitDefinition.MAX_ENABLED


    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp),
    ) {
        // Header row: "Habits" title + "+ New" action
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(
                text = "HABITS",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clickable(onClick = onAddHabit)
                    .padding(8.dp),
            ) {
                FtwText(
                    text = "+ NEW",
                    style = FtwTheme.typography.textSmallBold,
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        FtwText(
            text = "max 5 active · counts days done, never resets",
            style = FtwTheme.typography.textSmall,
            alpha = 0.6f,
            color = FtwTheme.colors.primaryTrans80,
        )

        if (showInline) {
            Spacer(modifier = Modifier.height(6.dp))
            FtwText(
                text = "max 5 active. disable one first.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
            )
        }

        Spacer(modifier = Modifier.height(18.dp))

        if (habits.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                FtwText(
                    text = "No habits yet. Tap + New to add one.",
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans80,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 32.dp),
            ) {
                items(habits, key = { it.id }) { habit ->
                    HabitRow(
                        habit = habit,
                        onClick = { onEditHabit(habit.id) },
                        onHistory = { onViewHistory(habit.id) },
                        onToggle = { enabled ->
                            if (habit.enabled == enabled) return@HabitRow
                            if (enabled) {
                                val activeCount = habits.count { it.id != habit.id && it.enabled }
                                if (activeCount >= HabitDefinition.MAX_ENABLED) {
                                    showInlineNote = true
                                    return@HabitRow
                                }
                            }
                            val next = habits.map {
                                if (it.id == habit.id) it.copy(enabled = enabled) else it
                            }
                            MainScope().launch {
                                withContext(Dispatchers.IO) {
                                    HabitsRegistry.replaceAll(context, next)
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun HabitRow(
    habit: HabitDefinition,
    onClick: () -> Unit,
    onHistory: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            FtwText(
                text = habit.name,
                style = FtwTheme.typography.textSmall,
                alpha = if (habit.enabled) 1f else 0.5f,
            )
            Spacer(modifier = Modifier.height(2.dp))
            FtwText(
                text = describeSchedule(habit.daysOfWeek),
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                alpha = 0.6f,
            )
        }
        Box(
            modifier = Modifier
                .clickable(onClick = onHistory)
                .padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            HistoryGlyph()
        }
        Spacer(modifier = Modifier.width(4.dp))
        Switch(
            checked = habit.enabled,
            onCheckedChange = onToggle,
            colors = SwitchDefaults.colors(),
        )
    }
}

/** Tiny dot grid echoing the history calendar — the per-row "see history" affordance. */
@Composable
private fun HistoryGlyph() {
    val color = FtwTheme.colors.primaryTrans80
    Column(verticalArrangement = Arrangement.spacedBy(2.5.dp)) {
        repeat(2) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.5.dp)) {
                repeat(3) {
                    Box(
                        modifier = Modifier
                            .size(3.dp)
                            .background(color.copy(alpha = 0.55f), CircleShape),
                    )
                }
            }
        }
    }
}

private fun describeSchedule(days: Set<Int>): String {
    if (days.size == 7) return "every day"
    if (days == WEEKDAYS) return "weekdays"
    if (days == WEEKENDS) return "weekends"
    return (1..7).filter { it in days }.joinToString(" ") { DAY_SHORT[it - 1] }
}

private val WEEKDAYS: Set<Int> = setOf(1, 2, 3, 4, 5)
private val WEEKENDS: Set<Int> = setOf(6, 7)
private val DAY_SHORT: List<String> = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

package com.vkpdeveloper.ftw.ui.compose.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.habits.HabitCheckInEntity
import com.vkpdeveloper.ftw.habits.HabitDay
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

private enum class Status { DONE, GRACE, MISSED }

private data class HistoryDay(val date: String, val status: Status)

private data class HistoryData(
    val name: String,
    val days: List<HistoryDay>,   // reverse-chronological
    val doneCount: Int,
    val graceCount: Int,
    val missedCount: Int,
    val since: String?,           // earliest check-in date, or null
)

@Composable
fun HabitHistoryScreen(habitId: String?) {
    val context = LocalContext.current
    val data by produceState<HistoryData?>(initialValue = null, habitId) {
        value = withContext(Dispatchers.IO) {
            val id = habitId ?: return@withContext null
            val (habit, checkIns) = HabitsRepository(context.applicationContext)
                .history(id) ?: return@withContext null
            buildHistory(habit.name, habit.daysOfWeek, checkIns)
        } ?: HistoryData("", emptyList(), 0, 0, 0, null)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp),
    ) {
        val d = data
        FtwText(
            text = "HISTORY",
            style = FtwTheme.typography.textSmallBold,
        )
        Spacer(modifier = Modifier.height(6.dp))
        FtwText(
            text = (d?.name ?: "").ifBlank { "—" },
            style = FtwTheme.typography.textLarge,
        )

        if (d != null && d.days.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            FtwText(
                text = summaryLine(d),
                style = FtwTheme.typography.textSmall,
                alpha = 0.7f,
                color = FtwTheme.colors.primaryTrans80,
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        when {
            d == null -> Unit // loading: render nothing extra
            d.days.isEmpty() -> Box(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                FtwText(
                    text = "no check-ins yet.",
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans80,
                )
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 32.dp),
            ) {
                // Group preserving the reverse-chronological order.
                val groups = d.days.groupBy { monthKey(it.date) }
                groups.forEach { (month, days) ->
                    item(key = "h_$month") {
                        Spacer(modifier = Modifier.height(8.dp))
                        FtwText(
                            text = month,
                            style = FtwTheme.typography.textSmallBold,
                            alpha = 0.5f,
                            color = FtwTheme.colors.primaryTrans80,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    items(days, key = { it.date }) { day -> HistoryRow(day) }
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(day: HistoryDay) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FtwText(
            text = dayLabel(day.date),
            style = FtwTheme.typography.textSmall,
            modifier = Modifier.weight(1f),
        )
        val (label, dim) = when (day.status) {
            Status.DONE -> "done" to false
            Status.GRACE -> "grace" to true
            Status.MISSED -> "missed" to true
        }
        FtwText(
            text = label,
            style = if (day.status == Status.DONE) FtwTheme.typography.textSmallBold
            else FtwTheme.typography.textSmall,
            alpha = if (dim) 0.5f else 1f,
            color = if (dim) FtwTheme.colors.primaryTrans80 else FtwTheme.colors.primary,
        )
    }
}

private fun summaryLine(d: HistoryData): String {
    val parts = mutableListOf("${d.doneCount} done")
    if (d.graceCount > 0) parts += "${d.graceCount} grace"
    if (d.missedCount > 0) parts += "${d.missedCount} missed"
    val tail = d.since?.let { " · since ${sinceLabel(it)}" } ?: ""
    return parts.joinToString(" · ") + tail
}

/**
 * Reconstruct the full scheduled-day timeline from the first stored check-in
 * up to today, classifying each scheduled day as done / grace / missed.
 * Missed days aren't stored as rows — they're the scheduled days with no
 * check-in strictly before today.
 */
private fun buildHistory(
    name: String,
    daysOfWeek: Set<Int>,
    checkIns: List<HabitCheckInEntity>,
): HistoryData {
    if (checkIns.isEmpty()) return HistoryData(name, emptyList(), 0, 0, 0, null)
    val byDate = checkIns.associateBy { it.date }
    val today = HabitDay.today()
    val start = checkIns.first().date // ordered ascending

    val out = ArrayList<HistoryDay>()
    var cursor = start
    while (cursor <= today) {
        if (HabitDay.isScheduled(cursor, daysOfWeek)) {
            val ci = byDate[cursor]
            val status = when {
                ci?.type == HabitCheckInEntity.TYPE_TAPPED -> Status.DONE
                ci?.type == HabitCheckInEntity.TYPE_GRACED -> Status.GRACE
                cursor < today -> Status.MISSED
                else -> null // today, not acted on yet → don't list
            }
            if (status != null) out += HistoryDay(cursor, status)
        }
        cursor = HabitDay.addDays(cursor, 1)
    }
    return HistoryData(
        name = name,
        days = out.asReversed(),
        doneCount = out.count { it.status == Status.DONE },
        graceCount = out.count { it.status == Status.GRACE },
        missedCount = out.count { it.status == Status.MISSED },
        since = start,
    )
}

private val rowFmt = SimpleDateFormat("EEE d MMM", Locale.US)
private val monthFmt = SimpleDateFormat("MMMM yyyy", Locale.US)
private val sinceFmt = SimpleDateFormat("d MMM", Locale.US)

private fun dayLabel(date: String): String =
    rowFmt.format(HabitDay.parseAtNoon(date).time).lowercase(Locale.US)

private fun monthKey(date: String): String =
    monthFmt.format(HabitDay.parseAtNoon(date).time).lowercase(Locale.US)

private fun sinceLabel(date: String): String =
    sinceFmt.format(HabitDay.parseAtNoon(date).time).lowercase(Locale.US)

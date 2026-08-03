package com.vkpdeveloper.ftw.ui.compose.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.habits.HabitCheckInEntity
import com.vkpdeveloper.ftw.habits.HabitDay
import com.vkpdeveloper.ftw.habits.HabitDefinition
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * State of one calendar day in the history grid.
 *
 *  - [DONE]    marked done → filled, full strength
 *  - [MISSED]  scheduled day never marked, after tracking began → hollow
 *  - [HOLIDAY] day the habit isn't scheduled → filled, highlighted vs. empty
 *  - [PENDING] today, not acted on yet → hollow, faint
 *  - [EMPTY]   no check-in possible (future / before start) → grayish, faintest
 */
private enum class DayStatus { DONE, MISSED, HOLIDAY, PENDING, EMPTY }

private data class MonthGrid(
    val title: String,        // "june 2026"
    val leadingBlanks: Int,   // empty cells before day 1, Monday-first
    val days: List<DayStatus> // one per day of the month, always full length
)

private data class HistoryData(
    val name: String,
    val months: List<MonthGrid>, // reverse-chronological
    val doneCount: Int,
    val elapsedCount: Int,       // scheduled days since tracking began, incl. today
    val missedCount: Int,
    val since: String?,          // earliest check-in date, or null
)

@Composable
fun HabitHistoryScreen(habitId: String?) {
    val context = LocalContext.current
    val data by produceState<HistoryData?>(initialValue = null, habitId) {
        value = withContext(Dispatchers.IO) {
            val id = habitId ?: return@withContext null
            val (habit, checkIns) = HabitsRepository(context.applicationContext)
                .history(id) ?: return@withContext null
            buildHistory(habit, checkIns)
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

        if (d != null && d.months.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            FtwText(
                text = summaryLine(d),
                style = FtwTheme.typography.textSmall,
                alpha = 0.7f,
                color = FtwTheme.colors.primaryTrans80,
            )
            Spacer(modifier = Modifier.height(14.dp))
            Legend()
        }

        Spacer(modifier = Modifier.height(20.dp))

        when {
            d == null -> Unit // loading: render nothing extra
            d.months.isEmpty() -> Box(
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
                d.months.forEach { month ->
                    item(key = month.title) {
                        MonthSection(month)
                    }
                }
            }
        }
    }
}

@Composable
private fun MonthSection(month: MonthGrid) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        FtwText(
            text = month.title,
            style = FtwTheme.typography.textSmallBold,
            alpha = 0.5f,
            color = FtwTheme.colors.primaryTrans80,
        )
        Spacer(modifier = Modifier.height(10.dp))
        WeekdayHeader()
        Spacer(modifier = Modifier.height(6.dp))
        val cells: List<DayStatus?> =
            List(month.leadingBlanks) { null } + month.days
        cells.chunked(7).forEach { week ->
            Row(modifier = Modifier.fillMaxWidth()) {
                week.forEach { status -> DayCell(status) }
                repeat(7 - week.size) { DayCell(status = null) }
            }
        }
    }
}

@Composable
private fun WeekdayHeader() {
    Row(modifier = Modifier.fillMaxWidth()) {
        listOf("m", "t", "w", "t", "f", "s", "s").forEach { label ->
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                FtwText(
                    text = label,
                    style = FtwTheme.typography.textSmall,
                    alpha = 0.3f,
                    color = FtwTheme.colors.primaryTrans80,
                )
            }
        }
    }
}

@Composable
private fun RowScope.DayCell(status: DayStatus?) {
    Box(
        modifier = Modifier.weight(1f).height(CELL_HEIGHT),
        contentAlignment = Alignment.Center,
    ) {
        if (status != null) Dot(status)
    }
}

@Composable
private fun Dot(status: DayStatus) {
    val color = FtwTheme.colors.primary
    val modifier = Modifier.size(DOT_SIZE)
    when (status) {
        DayStatus.DONE -> Box(
            modifier.background(color.copy(alpha = DOT_ALPHA_DONE), CircleShape),
        )
        DayStatus.HOLIDAY -> Box(
            modifier.background(color.copy(alpha = DOT_ALPHA_HOLIDAY), CircleShape),
        )
        DayStatus.EMPTY -> Box(
            modifier.background(color.copy(alpha = DOT_ALPHA_EMPTY), CircleShape),
        )
        DayStatus.MISSED -> Box(
            modifier.border(DOT_STROKE, color.copy(alpha = DOT_ALPHA_MISSED), CircleShape),
        )
        DayStatus.PENDING -> Box(
            modifier.border(DOT_STROKE, color.copy(alpha = DOT_ALPHA_PENDING), CircleShape),
        )
    }
}

@Composable
private fun Legend() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        LegendEntry(DayStatus.DONE, "done")
        Spacer(modifier = Modifier.width(14.dp))
        LegendEntry(DayStatus.MISSED, "missed")
        Spacer(modifier = Modifier.width(14.dp))
        LegendEntry(DayStatus.HOLIDAY, "off-day")
        Spacer(modifier = Modifier.width(14.dp))
        LegendEntry(DayStatus.EMPTY, "rest")
    }
}

@Composable
private fun LegendEntry(status: DayStatus, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Dot(status)
        Spacer(modifier = Modifier.width(6.dp))
        FtwText(
            text = label,
            style = FtwTheme.typography.textSmall,
            alpha = 0.5f,
            color = FtwTheme.colors.primaryTrans80,
        )
    }
}

private fun summaryLine(d: HistoryData): String {
    val parts = mutableListOf("${d.doneCount} of ${d.elapsedCount} days done")
    if (d.missedCount > 0) parts += "${d.missedCount} missed"
    val tail = d.since?.let { " · since ${sinceLabel(it)}" } ?: ""
    return parts.joinToString(" · ") + tail
}

/**
 * Build one full-month dot grid per month, from the month tracking began up
 * to the current month, newest first. Every month renders all of its days
 * regardless of activity — nothing is ever cleared. Missed days aren't stored
 * as rows; they're the scheduled days with no check-in, from
 * [HabitDefinition.startDate] up to yesterday.
 *
 * Legacy GRACED rows (from the old 21-day cycle, which forgave one miss per
 * cycle) aren't done days, so they render as misses.
 */
private fun buildHistory(
    habit: HabitDefinition,
    checkIns: List<HabitCheckInEntity>,
): HistoryData {
    val today = HabitDay.today()
    if (today < habit.startDate) {
        return HistoryData(habit.name, emptyList(), 0, 0, 0, null)
    }
    val byDate = checkIns.associateBy { it.date }
    // Anchor on startDate, not the first check-in: a habit started in March and
    // first marked in May still owes March and April their missed days, and the
    // tally has to match home's.
    val firstMonth = minOf(habit.startDate, today).take(7)

    // Tracking runs from startDate, not from the first check-in: a scheduled
    // day the user never marked is a miss even if it came before they first
    // opened the habit. That keeps this grid's tally equal to home's "n/m".
    fun statusOf(date: String): DayStatus {
        val ci = byDate[date]
        return when {
            ci?.type == HabitCheckInEntity.TYPE_TAPPED -> DayStatus.DONE
            date > today || date < habit.startDate -> DayStatus.EMPTY
            !HabitDay.isScheduled(date, habit.daysOfWeek) -> DayStatus.HOLIDAY
            date == today -> DayStatus.PENDING
            else -> DayStatus.MISSED
        }
    }

    val months = ArrayList<MonthGrid>()
    var done = 0
    var missed = 0
    var pending = 0
    val cal = HabitDay.parseAtNoon(today.take(7) + "-01")
    var guard = 0
    while (guard++ < MAX_MONTHS) {
        val monthFirst = isoFmt.format(cal.time)
        val prefix = monthFirst.take(7)
        val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val days = (1..daysInMonth).map { dayNum ->
            val status = statusOf("%s-%02d".format(Locale.US, prefix, dayNum))
            when (status) {
                DayStatus.DONE -> done++
                DayStatus.MISSED -> missed++
                DayStatus.PENDING -> pending++
                else -> Unit
            }
            status
        }
        months += MonthGrid(
            title = monthTitle(monthFirst),
            leadingBlanks = HabitDay.isoWeekday(monthFirst) - 1,
            days = days,
        )
        if (prefix <= firstMonth) break
        cal.add(Calendar.MONTH, -1)
    }

    // done + missed + today-if-scheduled: the scheduled days the habit has been
    // alive for, matching the "n/m" tally home shows.
    return HistoryData(
        name = habit.name,
        months = months,
        doneCount = done,
        elapsedCount = done + missed + pending,
        missedCount = missed,
        since = habit.startDate,
    )
}

private val CELL_HEIGHT = 32.dp
private val DOT_SIZE = 9.dp
private val DOT_STROKE = 1.5.dp

private const val DOT_ALPHA_DONE = 0.9f
private const val DOT_ALPHA_MISSED = 0.55f
private const val DOT_ALPHA_PENDING = 0.3f
private const val DOT_ALPHA_HOLIDAY = 0.3f
private const val DOT_ALPHA_EMPTY = 0.12f

private const val MAX_MONTHS = 60

private val isoFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
private val monthFmt = SimpleDateFormat("MMMM yyyy", Locale.US)
private val sinceFmt = SimpleDateFormat("d MMM", Locale.US)

private fun monthTitle(date: String): String =
    monthFmt.format(HabitDay.parseAtNoon(date).time).lowercase(Locale.US)

private fun sinceLabel(date: String): String =
    sinceFmt.format(HabitDay.parseAtNoon(date).time).lowercase(Locale.US)

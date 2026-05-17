package com.vkpdeveloper.ftw.habits

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Pure date arithmetic on ISO yyyy-MM-dd strings, using the device's local
 * timezone. Strings sort lexically the same way they sort chronologically,
 * so we can compare them with the natural [String] ordering.
 *
 * The "habit day" boundary lives at 04:00 local — see [today]. Subtracting
 * four hours from the wall clock and reading the resulting calendar date
 * folds 00:00–03:59 onto the previous habit day for free.
 */
object HabitDay {

    const val ROLLOVER_HOUR = 4

    private val isoFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }

    /** ISO date for the "habit day" containing [now]. */
    fun today(now: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        cal.add(Calendar.HOUR_OF_DAY, -ROLLOVER_HOUR)
        return isoFmt.format(cal.time)
    }

    /** Wall-clock "now + days at 04:00" used by the daily worker scheduler. */
    fun nextRolloverAfter(now: Long = System.currentTimeMillis()): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        cal.set(Calendar.HOUR_OF_DAY, ROLLOVER_HOUR)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= now) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    fun parseAtNoon(date: String): Calendar {
        val cal = Calendar.getInstance()
        cal.time = isoFmt.parse(date) ?: error("Invalid date: $date")
        cal.set(Calendar.HOUR_OF_DAY, 12)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal
    }

    /** [to] - [from] in whole days, robust to DST. */
    fun daysBetween(from: String, to: String): Int {
        val a = parseAtNoon(from).timeInMillis
        val b = parseAtNoon(to).timeInMillis
        return Math.round((b - a).toDouble() / 86_400_000.0).toInt()
    }

    fun addDays(date: String, n: Int): String {
        val cal = parseAtNoon(date)
        cal.add(Calendar.DAY_OF_YEAR, n)
        return isoFmt.format(cal.time)
    }
}

/**
 * What the home screen renders for one habit on one day.
 */
data class HabitDisplayState(
    /** 0..21. The number printed after the habit name. */
    val streakInCycle: Int,
    /** 1..21, or 0 if the cycle hasn't started yet (future startDate / no first tap). */
    val cycleDay: Int,
    val isDoneToday: Boolean,
    val canTapToday: Boolean,
    /** null when no first tap has happened yet. */
    val cycleStartDate: String?,
    val graceUsedInCycle: Boolean,
)

/**
 * What [StreakCalculator.evaluate] hands back to the repository: the
 * authoritative new runtime row, any graced check-ins to materialise, and
 * the display state for "today".
 */
data class HabitEvaluation(
    val runtime: HabitRuntimeEntity,
    val newCheckIns: List<HabitCheckInEntity>,
    val display: HabitDisplayState,
)

/**
 * Pure 21-day Rule-Z streak calculator.
 *
 * Inputs are read-only; outputs describe the writes the caller should
 * commit. Calling [evaluate] twice with the same inputs is a no-op (the
 * graced check-ins it returns are already-stored after the first commit, so
 * the second call returns an empty [HabitEvaluation.newCheckIns]).
 *
 * Rule Z (the strict-with-grace rule the user picked):
 *  - The cycle starts on the day of the user's first TAPPED check-in
 *    (lazily; before that the cycle hasn't started).
 *  - Each habit day inside the cycle is either TAPPED, GRACED, or "missed".
 *  - At rollover, each past day is settled:
 *      • TAPPED → keep going.
 *      • Missed AND grace not yet used in this cycle → mark GRACED, consume
 *        grace.
 *      • Missed AND grace already used → HARD RESET: a fresh cycle starts
 *        the day after the missed day, grace becomes available again.
 *  - Reaching day 21 of the cycle (whether by tap or grace) completes the
 *    cycle: a fresh cycle starts the next day, grace resets.
 */
object StreakCalculator {

    fun evaluate(
        habit: HabitDefinition,
        runtime: HabitRuntimeEntity?,
        checkIns: List<HabitCheckInEntity>,
        today: String,
        now: Long = System.currentTimeMillis(),
    ): HabitEvaluation {
        val cycleLen = HabitDefinition.CYCLE_LENGTH_DAYS

        // 1. Future startDate → habit hasn't begun. No cycle, no tap.
        if (today < habit.startDate) {
            return HabitEvaluation(
                runtime = runtime ?: HabitRuntimeEntity(
                    habitId = habit.id,
                    cycleStartDate = null,
                    graceUsedInCycle = false,
                    lastEvaluatedDate = null,
                    updatedAt = now,
                ),
                newCheckIns = emptyList(),
                display = HabitDisplayState(
                    streakInCycle = 0,
                    cycleDay = 0,
                    isDoneToday = false,
                    canTapToday = false,
                    cycleStartDate = null,
                    graceUsedInCycle = false,
                ),
            )
        }

        val byDate = checkIns.associateBy { it.date }
        val firstTap = checkIns.firstOrNull { it.type == HabitCheckInEntity.TYPE_TAPPED }?.date

        // 2. No tap yet AND no runtime cycleStart → cycle not started; tap allowed today.
        if (firstTap == null && (runtime?.cycleStartDate == null)) {
            return HabitEvaluation(
                runtime = HabitRuntimeEntity(
                    habitId = habit.id,
                    cycleStartDate = null,
                    graceUsedInCycle = false,
                    lastEvaluatedDate = null,
                    updatedAt = now,
                ),
                newCheckIns = emptyList(),
                display = HabitDisplayState(
                    streakInCycle = 0,
                    cycleDay = 0,
                    isDoneToday = false,
                    canTapToday = true,
                    cycleStartDate = null,
                    graceUsedInCycle = false,
                ),
            )
        }

        var cycleStart = runtime?.cycleStartDate ?: firstTap!!
        var grace = runtime?.graceUsedInCycle ?: false
        var lastEval: String? = runtime?.lastEvaluatedDate

        val walkStart = when {
            lastEval == null -> cycleStart
            lastEval < cycleStart -> cycleStart
            else -> HabitDay.addDays(lastEval, 1)
        }

        val newCheckIns = mutableListOf<HabitCheckInEntity>()

        // 3. Walk every fully-elapsed day from walkStart up to (but not including) today.
        var cursor = walkStart
        while (cursor < today) {
            val dayInCycle = HabitDay.daysBetween(cycleStart, cursor) + 1
            val ci = byDate[cursor]
            val tappedOrGraced = ci != null &&
                (ci.type == HabitCheckInEntity.TYPE_TAPPED || ci.type == HabitCheckInEntity.TYPE_GRACED)

            if (tappedOrGraced) {
                if (dayInCycle == cycleLen) {
                    // Cycle completes after this day.
                    cycleStart = HabitDay.addDays(cursor, 1)
                    grace = false
                }
            } else if (!grace) {
                // First miss in this cycle → forgive it, materialise a GRACED row.
                newCheckIns += HabitCheckInEntity(
                    habitId = habit.id,
                    date = cursor,
                    type = HabitCheckInEntity.TYPE_GRACED,
                    createdAt = now,
                )
                grace = true
                if (dayInCycle == cycleLen) {
                    cycleStart = HabitDay.addDays(cursor, 1)
                    grace = false
                }
            } else {
                // Second miss in this cycle → hard reset; a new cycle starts the
                // day after this missed day. Grace becomes available again.
                cycleStart = HabitDay.addDays(cursor, 1)
                grace = false
            }
            lastEval = cursor
            cursor = HabitDay.addDays(cursor, 1)
        }

        val updatedRuntime = HabitRuntimeEntity(
            habitId = habit.id,
            cycleStartDate = cycleStart,
            graceUsedInCycle = grace,
            lastEvaluatedDate = lastEval,
            updatedAt = now,
        )

        // 4. Compute today's display from the (possibly updated) cycleStart and the
        //    union of stored + freshly-graced check-ins.
        val mergedByDate = byDate + newCheckIns.associateBy { it.date }
        val cycleDay = if (today < cycleStart) {
            0
        } else {
            (HabitDay.daysBetween(cycleStart, today) + 1).coerceAtMost(cycleLen)
        }

        var streak = 0
        var d = cycleStart
        while (d <= today) {
            val ci = mergedByDate[d]
            when {
                ci?.type == HabitCheckInEntity.TYPE_TAPPED -> streak++
                d < today && ci?.type == HabitCheckInEntity.TYPE_GRACED -> streak++
                // today not counted unless tapped
            }
            d = HabitDay.addDays(d, 1)
        }
        if (streak > cycleLen) streak = cycleLen

        val isDoneToday = byDate[today]?.type == HabitCheckInEntity.TYPE_TAPPED
        val canTapToday = !isDoneToday && today >= habit.startDate

        return HabitEvaluation(
            runtime = updatedRuntime,
            newCheckIns = newCheckIns,
            display = HabitDisplayState(
                streakInCycle = streak,
                cycleDay = cycleDay,
                isDoneToday = isDoneToday,
                canTapToday = canTapToday,
                cycleStartDate = cycleStart,
                graceUsedInCycle = grace,
            ),
        )
    }
}

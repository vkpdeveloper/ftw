package com.vkpdeveloper.ftw.helper

import com.vkpdeveloper.ftw.data.SearchResult
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Natural-language date math.
 *
 * Supports things like:
 *   - "tomorrow", "yesterday", "today", "now"
 *   - "in 3 days", "in 2 weeks", "in 1 month", "in 90 minutes"
 *   - "3 days ago", "2 weeks ago"
 *   - "next monday", "last friday", "this saturday"
 *   - "3 weeks from monday"
 *   - "monday + 5 days", "tomorrow + 3 hours"
 *
 * Returns a [SearchResult.DateMath] with a humanised result. Returns null
 * when the query is clearly not a date-math expression so the matcher can
 * fall back to other search results.
 */
object DateMathHelper {

    private val unitMap: Map<String, Int> = mapOf(
        "minute" to Calendar.MINUTE, "minutes" to Calendar.MINUTE,
        "min" to Calendar.MINUTE, "mins" to Calendar.MINUTE, "m" to Calendar.MINUTE,
        "hour" to Calendar.HOUR_OF_DAY, "hours" to Calendar.HOUR_OF_DAY,
        "hr" to Calendar.HOUR_OF_DAY, "hrs" to Calendar.HOUR_OF_DAY, "h" to Calendar.HOUR_OF_DAY,
        "day" to Calendar.DAY_OF_YEAR, "days" to Calendar.DAY_OF_YEAR,
        "week" to Calendar.WEEK_OF_YEAR, "weeks" to Calendar.WEEK_OF_YEAR,
        "wk" to Calendar.WEEK_OF_YEAR, "wks" to Calendar.WEEK_OF_YEAR,
        "month" to Calendar.MONTH, "months" to Calendar.MONTH,
        "mo" to Calendar.MONTH, "mos" to Calendar.MONTH,
        "year" to Calendar.YEAR, "years" to Calendar.YEAR,
        "yr" to Calendar.YEAR, "yrs" to Calendar.YEAR, "y" to Calendar.YEAR,
    )

    private val weekdays: Map<String, Int> = mapOf(
        "sunday" to Calendar.SUNDAY, "sun" to Calendar.SUNDAY,
        "monday" to Calendar.MONDAY, "mon" to Calendar.MONDAY,
        "tuesday" to Calendar.TUESDAY, "tue" to Calendar.TUESDAY, "tues" to Calendar.TUESDAY,
        "wednesday" to Calendar.WEDNESDAY, "wed" to Calendar.WEDNESDAY,
        "thursday" to Calendar.THURSDAY, "thu" to Calendar.THURSDAY, "thurs" to Calendar.THURSDAY,
        "friday" to Calendar.FRIDAY, "fri" to Calendar.FRIDAY,
        "saturday" to Calendar.SATURDAY, "sat" to Calendar.SATURDAY,
    )

    // Built once: evaluate() runs on every search keystroke.
    private val whitespaceRegex = Regex("\\s+")
    private val keywordRegex = Regex(
        "\\b(in|from|ago|before|after|next|last|this|previous|tomorrow|today|yesterday|now)\\b"
    )
    private val unitRegex = Regex("\\b(${unitMap.keys.joinToString("|")})\\b")
    private val weekdayRegex = Regex("\\b(${weekdays.keys.joinToString("|")})\\b")
    private val digitRegex = Regex("\\d")
    private val inNUnit = Regex("^in\\s+(\\d+(?:\\.\\d+)?)\\s+([a-z]+)$")
    private val nUnitFromNow = Regex("^(\\d+(?:\\.\\d+)?)\\s+([a-z]+)\\s+(?:from\\s+now|after\\s+now|later)$")
    private val nUnitAgo = Regex("^(\\d+(?:\\.\\d+)?)\\s+([a-z]+)\\s+ago$")
    private val relativeWeekday = Regex("^(next|last|previous|this)\\s+([a-z]+)$")
    private val nUnitFromAnchor = Regex("^(\\d+(?:\\.\\d+)?)\\s+([a-z]+)\\s+(?:from|after)\\s+(.+)$")
    private val nUnitBeforeAnchor = Regex("^(\\d+(?:\\.\\d+)?)\\s+([a-z]+)\\s+before\\s+(.+)$")
    private val anchorPlusMinus = Regex("^(.+?)\\s*([+-])\\s*(\\d+(?:\\.\\d+)?)\\s+([a-z]+)$")

    private val displayDate = SimpleDateFormat("EEE, d MMM yyyy", Locale.getDefault())
    private val displayDateTime = SimpleDateFormat("EEE, d MMM yyyy · h:mm a", Locale.getDefault())

    fun evaluate(rawQuery: String): SearchResult.DateMath? {
        if (rawQuery.isBlank()) return null
        val q = rawQuery.trim().lowercase().replace(whitespaceRegex, " ")

        // Bail early on inputs that almost certainly aren't date expressions.
        if (!looksLikeDateMath(q)) return null

        return try {
            val (cal, hasTime) = resolveExpression(q) ?: return null
            val result = if (hasTime) displayDateTime.format(cal.time) else displayDate.format(cal.time)
            SearchResult.DateMath(
                expression = rawQuery.trim(),
                result = result,
                hint = humanizeOffset(cal)
            )
        } catch (_: Exception) {
            null
        }
    }

    // ─── Heuristic gate ────────────────────────────────────────────────────

    private fun looksLikeDateMath(q: String): Boolean {
        if (q == "now" || q == "today" || q == "tomorrow" || q == "yesterday") return true
        if (!keywordRegex.containsMatchIn(q)) return false
        // Require either a unit, a weekday, or a number to avoid eating a stray "in" query.
        return unitRegex.containsMatchIn(q) ||
            weekdayRegex.containsMatchIn(q) ||
            digitRegex.containsMatchIn(q) ||
            q == "tomorrow" || q == "yesterday" || q == "today" || q == "now"
    }

    // ─── Expression resolution ─────────────────────────────────────────────

    /**
     * Returns (calendar, hasTimeComponent) or null on failure.
     */
    private fun resolveExpression(q: String): Pair<Calendar, Boolean>? {
        // 1. Pure anchors.
        when (q) {
            "now" -> return now() to true
            "today" -> return today() to false
            "tomorrow" -> return today().also { it.add(Calendar.DAY_OF_YEAR, 1) } to false
            "yesterday" -> return today().also { it.add(Calendar.DAY_OF_YEAR, -1) } to false
        }

        // 2. "in N <unit>"  /  "N <unit> from now"  /  "N <unit> ago"
        inNUnit.matchEntire(q)?.let {
            val n = it.groupValues[1].toDouble()
            val unit = unitMap[it.groupValues[2]] ?: return null
            return applyOffset(now(), unit, n) to isTimeUnit(unit)
        }
        nUnitFromNow.matchEntire(q)?.let {
            val n = it.groupValues[1].toDouble()
            val unit = unitMap[it.groupValues[2]] ?: return null
            return applyOffset(now(), unit, n) to isTimeUnit(unit)
        }
        nUnitAgo.matchEntire(q)?.let {
            val n = it.groupValues[1].toDouble()
            val unit = unitMap[it.groupValues[2]] ?: return null
            return applyOffset(now(), unit, -n) to isTimeUnit(unit)
        }

        // 3. "next/last/this <weekday>"
        relativeWeekday.matchEntire(q)?.let {
            val direction = it.groupValues[1]
            val day = weekdays[it.groupValues[2]] ?: return null
            return resolveWeekday(day, direction) to false
        }

        // 4. "<weekday>" alone — interpret as upcoming weekday.
        weekdays[q]?.let { day -> return resolveWeekday(day, "next") to false }

        // 5. "N <unit> from <anchor>" / "N <unit> after <anchor>"
        nUnitFromAnchor.matchEntire(q)?.let {
            val n = it.groupValues[1].toDouble()
            val unit = unitMap[it.groupValues[2]] ?: return null
            val (anchor, hasTime) = resolveExpression(it.groupValues[3]) ?: return null
            return applyOffset(anchor, unit, n) to (hasTime || isTimeUnit(unit))
        }

        // 6. "N <unit> before <anchor>"
        nUnitBeforeAnchor.matchEntire(q)?.let {
            val n = it.groupValues[1].toDouble()
            val unit = unitMap[it.groupValues[2]] ?: return null
            val (anchor, hasTime) = resolveExpression(it.groupValues[3]) ?: return null
            return applyOffset(anchor, unit, -n) to (hasTime || isTimeUnit(unit))
        }

        // 7. "<anchor> + N <unit>" / "<anchor> - N <unit>"
        anchorPlusMinus.matchEntire(q)?.let {
            val (anchor, hasTime) = resolveExpression(it.groupValues[1].trim()) ?: return null
            val signMul = if (it.groupValues[2] == "+") 1.0 else -1.0
            val n = it.groupValues[3].toDouble() * signMul
            val unit = unitMap[it.groupValues[4]] ?: return null
            return applyOffset(anchor, unit, n) to (hasTime || isTimeUnit(unit))
        }

        return null
    }

    // ─── Calendar helpers ──────────────────────────────────────────────────

    private fun now(): Calendar = Calendar.getInstance()

    private fun today(): Calendar = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    private fun isTimeUnit(field: Int): Boolean =
        field == Calendar.MINUTE || field == Calendar.HOUR_OF_DAY

    private fun applyOffset(base: Calendar, field: Int, amount: Double): Calendar {
        val cal = base.clone() as Calendar
        when (field) {
            Calendar.MINUTE -> cal.add(Calendar.SECOND, (amount * 60).toInt())
            Calendar.HOUR_OF_DAY -> cal.add(Calendar.MINUTE, (amount * 60).toInt())
            Calendar.DAY_OF_YEAR -> cal.add(Calendar.HOUR_OF_DAY, (amount * 24).toInt())
            Calendar.WEEK_OF_YEAR -> cal.add(Calendar.DAY_OF_YEAR, (amount * 7).toInt())
            Calendar.MONTH -> {
                cal.add(Calendar.MONTH, amount.toInt())
                if (amount % 1 != 0.0) cal.add(Calendar.DAY_OF_YEAR, ((amount % 1) * 30).toInt())
            }
            Calendar.YEAR -> {
                cal.add(Calendar.YEAR, amount.toInt())
                if (amount % 1 != 0.0) cal.add(Calendar.DAY_OF_YEAR, ((amount % 1) * 365).toInt())
            }
            else -> cal.add(field, amount.toInt())
        }
        return cal
    }

    private fun resolveWeekday(targetDay: Int, direction: String): Calendar {
        val cal = today()
        val current = cal.get(Calendar.DAY_OF_WEEK)
        val delta = when (direction) {
            "last", "previous" -> {
                val raw = targetDay - current
                if (raw >= 0) raw - 7 else raw
            }
            "this" -> {
                val raw = targetDay - current
                if (raw < 0) raw + 7 else raw
            }
            else /* next */ -> {
                val raw = targetDay - current
                if (raw <= 0) raw + 7 else raw
            }
        }
        cal.add(Calendar.DAY_OF_YEAR, delta)
        return cal
    }

    private fun humanizeOffset(target: Calendar): String {
        val nowMs = System.currentTimeMillis()
        val diffMs = target.timeInMillis - nowMs
        val absMs = kotlin.math.abs(diffMs)
        val direction = if (diffMs >= 0) "from now" else "ago"

        val minute = 60_000L
        val hour = 60 * minute
        val day = 24 * hour
        val week = 7 * day

        val text = when {
            absMs < minute -> "just now"
            absMs < hour -> "${absMs / minute} min"
            absMs < day -> "${absMs / hour} hr ${(absMs % hour) / minute} min"
            absMs < week * 2 -> "${absMs / day} day"
            absMs < day * 60 -> "${absMs / week} wk"
            else -> "${absMs / day} days"
        }
        return if (text == "just now") text else "$text $direction"
    }
}

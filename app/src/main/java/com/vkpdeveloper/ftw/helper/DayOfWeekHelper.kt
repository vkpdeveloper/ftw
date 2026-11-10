package com.vkpdeveloper.ftw.helper

import com.vkpdeveloper.ftw.data.SearchResult
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

object DayOfWeekHelper {

    private val months = mapOf(
        "jan" to 0, "january" to 0,
        "feb" to 1, "february" to 1,
        "mar" to 2, "march" to 2,
        "apr" to 3, "april" to 3,
        "may" to 4,
        "jun" to 5, "june" to 5,
        "jul" to 6, "july" to 6,
        "aug" to 7, "august" to 7,
        "sep" to 8, "sept" to 8, "september" to 8,
        "oct" to 9, "october" to 9,
        "nov" to 10, "november" to 10,
        "dec" to 11, "december" to 11,
    )

    private val whitespaceRegex = Regex("\\s+")
    private val dayFormat = SimpleDateFormat("EEEE", Locale.getDefault())
    private val fullFormat = SimpleDateFormat("EEE, d MMM yyyy", Locale.getDefault())

    // Patterns:
    // "16 Aug", "16 Aug 2026", "16th August", "16th August 2026"
    // "Aug 16", "August 16", "Aug 16 2026", "August 16th 2026"
    // "16-Aug-2026", "16/Aug/2026", "16-08-2026", "16/08/2026"
    // "2026-08-16", "2026/08/16"
    private val dayMonthYear = Regex(
        "^(\\d{1,2})(?:st|nd|rd|th)?[\\s./-](${months.keys.joinToString("|")})[\\s./-]?(\\d{4})?$"
    )
    private val monthDayYear = Regex(
        "^(${months.keys.joinToString("|")})[\\s./-](\\d{1,2})(?:st|nd|rd|th)?[,\\s./-]*(\\d{4})?$"
    )
    private val numericDMY = Regex(
        "^(\\d{1,2})[/-](\\d{1,2})[/-](\\d{4})$"
    )
    private val isoYMD = Regex(
        "^(\\d{4})[/-](\\d{1,2})[/-](\\d{1,2})$"
    )

    fun evaluate(rawQuery: String): SearchResult.DateMath? {
        if (rawQuery.isBlank()) return null
        val q = rawQuery.trim().lowercase().replace(whitespaceRegex, " ")
        val cal = parse(q) ?: return null
        val dayName = dayFormat.format(cal.time)
        val fullDate = fullFormat.format(cal.time)
        return SearchResult.DateMath(
            expression = rawQuery.trim(),
            result = dayName,
            hint = fullDate
        )
    }

    private fun parse(q: String): Calendar? {
        val currentYear = Calendar.getInstance().get(Calendar.YEAR)

        dayMonthYear.matchEntire(q)?.let {
            val day = it.groupValues[1].toIntOrNull() ?: return null
            val month = months[it.groupValues[2]] ?: return null
            val year = it.groupValues[3].toIntOrNull() ?: currentYear
            return buildCal(year, month, day)
        }

        monthDayYear.matchEntire(q)?.let {
            val month = months[it.groupValues[1]] ?: return null
            val day = it.groupValues[2].toIntOrNull() ?: return null
            val year = it.groupValues[3].toIntOrNull() ?: currentYear
            return buildCal(year, month, day)
        }

        isoYMD.matchEntire(q)?.let {
            val year = it.groupValues[1].toIntOrNull() ?: return null
            val month = (it.groupValues[2].toIntOrNull() ?: return null) - 1
            val day = it.groupValues[3].toIntOrNull() ?: return null
            return buildCal(year, month, day)
        }

        numericDMY.matchEntire(q)?.let {
            val a = it.groupValues[1].toIntOrNull() ?: return null
            val b = it.groupValues[2].toIntOrNull() ?: return null
            val year = it.groupValues[3].toIntOrNull() ?: return null
            // Ambiguous: treat as d/m/y
            val day = a
            val month = b - 1
            return buildCal(year, month, day)
        }

        return null
    }

    private fun buildCal(year: Int, month: Int, day: Int): Calendar? {
        if (month < 0 || month > 11 || day < 1 || day > 31) return null
        val cal = Calendar.getInstance()
        cal.set(Calendar.YEAR, year)
        cal.set(Calendar.MONTH, month)
        cal.set(Calendar.DAY_OF_MONTH, day)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        // Validate the date didn't overflow (e.g. 31 Feb -> March)
        if (cal.get(Calendar.MONTH) != month || cal.get(Calendar.DAY_OF_MONTH) != day) return null
        return cal
    }
}

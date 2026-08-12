package com.vkpdeveloper.ftw.chatgpt.tools

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Argument hardening shared by every tool implementation.
 *
 * The model's arguments are untrusted input even though the schema is strict:
 * `strict` is enforced by the API, not by us, and a malformed or hostile
 * arguments blob has to fail as a typed tool error rather than an exception.
 */
internal class ToolInputException(val code: String, message: String) : IllegalArgumentException(message)

internal object ToolInput {
    const val MAX_DATE_RANGE_DAYS = 366

    private val dateRegex = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    fun requireOnlyKeys(args: JSONObject, vararg allowed: String) {
        val allowedSet = allowed.toSet()
        val unknown = args.keys().asSequence().firstOrNull { it !in allowedSet }
        if (unknown != null) throw ToolInputException("unknown_argument", "Unknown argument: $unknown")
        val missing = allowed.firstOrNull { !args.has(it) }
        if (missing != null) throw ToolInputException("missing_argument", "Missing argument: $missing")
    }

    fun dateRange(start: String, end: String, maxDays: Int = MAX_DATE_RANGE_DAYS): DateRange {
        val startCalendar = parseDate(start)
        val endCalendar = parseDate(end)
        if (startCalendar.after(endCalendar)) {
            throw ToolInputException("invalid_date_range", "start_date must not be after end_date.")
        }
        val cursor = startCalendar.clone() as Calendar
        var days = 0
        while (cursor.before(endCalendar) && days <= maxDays) {
            cursor.add(Calendar.DAY_OF_MONTH, 1)
            days++
        }
        if (days > maxDays) {
            throw ToolInputException("date_range_too_large", "Date ranges are limited to $maxDays days.")
        }
        return DateRange(start, end)
    }

    fun optionalDateRange(start: String?, end: String?) {
        start?.let { parseDate(it) }
        end?.let { parseDate(it) }
        if (start != null && end != null) dateRange(start, end)
    }

    /** Local midnight opening [date]. */
    fun startOfDayMillis(date: String): Long = parseDate(date).apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** Local midnight opening the day after [date], i.e. the exclusive end of [date]. */
    fun endOfDayMillis(date: String): Long = parseDate(date).apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_MONTH, 1)
    }.timeInMillis

    fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())

    private fun parseDate(value: String): Calendar {
        if (!dateRegex.matches(value)) throw ToolInputException("invalid_date", "Dates must use YYYY-MM-DD.")
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
        val parsed = runCatching { format.parse(value) }.getOrNull()
            ?: throw ToolInputException("invalid_date", "Invalid calendar date: $value")
        return Calendar.getInstance().apply { time = parsed }
    }

    data class DateRange(val start: String, val end: String)
}

internal fun JSONObject.requiredString(key: String, maxLength: Int = 120): String {
    val value = opt(key)
    if (value !is String) throw ToolInputException("invalid_argument", "$key must be a string.")
    val trimmed = value.trim()
    if (trimmed.isEmpty() || trimmed.length > maxLength) {
        throw ToolInputException("invalid_argument", "$key has an invalid length.")
    }
    return trimmed
}

internal fun JSONObject.optionalString(key: String, maxLength: Int): String? {
    val value = opt(key)
    if (value == null || value == JSONObject.NULL) return null
    if (value !is String) throw ToolInputException("invalid_argument", "$key must be a string or null.")
    val trimmed = value.trim()
    if (trimmed.length > maxLength) throw ToolInputException("invalid_argument", "$key is too long.")
    return trimmed.takeIf { it.isNotEmpty() }
}

internal fun JSONObject.requiredStringArray(key: String, min: Int, max: Int, maxLength: Int): List<String> {
    val value = opt(key)
    if (value !is JSONArray) throw ToolInputException("invalid_argument", "$key must be an array of strings.")
    val items = (0 until value.length()).map { index ->
        val item = value.opt(index)
        if (item !is String) throw ToolInputException("invalid_argument", "$key must contain only strings.")
        val trimmed = item.trim()
        if (trimmed.length > maxLength) throw ToolInputException("invalid_argument", "$key has an entry that is too long.")
        trimmed
    }.filter { it.isNotEmpty() }
    if (items.size !in min..max) {
        throw ToolInputException("invalid_argument", "$key must hold between $min and $max entries.")
    }
    return items
}

internal fun JSONObject.requiredInt(key: String, min: Int, max: Int): Int {
    val value = opt(key)
    if (value !is Number || value.toDouble() % 1.0 != 0.0) {
        throw ToolInputException("invalid_argument", "$key must be a whole number.")
    }
    val number = value.toLong()
    if (number !in min.toLong()..max.toLong()) {
        throw ToolInputException("invalid_argument", "$key must be between $min and $max.")
    }
    return number.toInt()
}

internal fun JSONObject.optionalInt(key: String, min: Int, max: Int): Int? {
    val value = opt(key)
    if (value == null || value == JSONObject.NULL) return null
    return requiredInt(key, min, max)
}

internal fun JSONObject.requiredBoolean(key: String): Boolean {
    val value = opt(key)
    if (value !is Boolean) throw ToolInputException("invalid_argument", "$key must be true or false.")
    return value
}

internal fun JSONObject.optionalFiniteDouble(key: String): Double? {
    val value = opt(key)
    if (value == null || value == JSONObject.NULL) return null
    if (value !is Number) throw ToolInputException("invalid_argument", "$key must be a number or null.")
    val number = value.toDouble()
    if (!number.isFinite()) throw ToolInputException("invalid_argument", "$key must be finite.")
    return number
}

internal fun String.safeText(maxLength: Int): String =
    replace(Regex("[\\u0000-\\u001F]"), " ").trim().take(maxLength)

internal fun String.maskedLastFour(): String {
    val suffix = filter { it.isLetterOrDigit() }.takeLast(4)
    return if (suffix.isBlank()) "" else "****$suffix"
}

internal fun JSONObject.putIfNotBlank(key: String, value: String): JSONObject {
    if (value.isNotBlank()) put(key, value)
    return this
}

internal fun JSONObject.putNullable(key: String, value: Any?): JSONObject = put(key, value ?: JSONObject.NULL)

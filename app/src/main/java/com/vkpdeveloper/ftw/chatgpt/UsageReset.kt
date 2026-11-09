package com.vkpdeveloper.ftw.chatgpt

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * When a usage limit resets, as people say it: "6:40 PM" today, "Mon, 9:00 AM"
 * within the week, "12 Nov" after that.
 */
internal fun resetTimeLabel(
    resetsAtMs: Long,
    nowMs: Long = System.currentTimeMillis(),
    is24Hour: Boolean = false,
    timeZone: TimeZone = TimeZone.getDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val time = if (is24Hour) "HH:mm" else "h:mm a"
    val now = Calendar.getInstance(timeZone, locale).apply { timeInMillis = nowMs }
    val reset = Calendar.getInstance(timeZone, locale).apply { timeInMillis = resetsAtMs }
    val sameDay = now.get(Calendar.YEAR) == reset.get(Calendar.YEAR) &&
        now.get(Calendar.DAY_OF_YEAR) == reset.get(Calendar.DAY_OF_YEAR)
    val pattern = when {
        sameDay -> time
        resetsAtMs - nowMs < 6 * DAY_MS -> "EEE, $time"
        else -> "d MMM"
    }
    return SimpleDateFormat(pattern, locale).apply { this.timeZone = timeZone }.format(Date(resetsAtMs))
}

/** The composer's placeholder while used up: "Back at 9:27 PM", "Back Mon, 9:00 AM", "Back 12 Nov". */
internal fun composerBackLabel(
    resetsAtMs: Long,
    nowMs: Long = System.currentTimeMillis(),
    is24Hour: Boolean = false,
    timeZone: TimeZone = TimeZone.getDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val now = Calendar.getInstance(timeZone, locale).apply { timeInMillis = nowMs }
    val reset = Calendar.getInstance(timeZone, locale).apply { timeInMillis = resetsAtMs }
    val sameDay = now.get(Calendar.YEAR) == reset.get(Calendar.YEAR) &&
        now.get(Calendar.DAY_OF_YEAR) == reset.get(Calendar.DAY_OF_YEAR)
    val label = resetTimeLabel(resetsAtMs, nowMs, is24Hour, timeZone, locale)
    return if (sameDay) "Back at $label" else "Back $label"
}

/** The status line once a plan is used up (C02). */
internal fun usageLimitMessage(resetsAtMs: Long?, nowMs: Long = System.currentTimeMillis(), is24Hour: Boolean = false): String =
    if (resetsAtMs != null && resetsAtMs > nowMs) {
        "Out of messages until ${resetTimeLabel(resetsAtMs, nowMs, is24Hour)}"
    } else {
        "Out of messages for now"
    }

/** "12% left, resets 6:40 PM" once less than [LOW_USAGE_PERCENT] is left; null otherwise. */
internal fun lowUsageLabel(
    remainingPercent: Int?,
    resetsAtMs: Long?,
    nowMs: Long = System.currentTimeMillis(),
    is24Hour: Boolean = false,
): String? {
    if (remainingPercent == null || remainingPercent <= 0 || remainingPercent >= LOW_USAGE_PERCENT) return null
    val reset = resetsAtMs?.takeIf { it > nowMs }?.let { ", resets ${resetTimeLabel(it, nowMs, is24Hour)}" }.orEmpty()
    return "$remainingPercent% left$reset"
}

private const val LOW_USAGE_PERCENT = 15

private const val DAY_MS = 24 * 60 * 60 * 1_000L

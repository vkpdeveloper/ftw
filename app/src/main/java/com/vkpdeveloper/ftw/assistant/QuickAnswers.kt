package com.vkpdeveloper.ftw.assistant

import android.content.Context
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.Calculator
import com.vkpdeveloper.ftw.helper.CurrencyHelper
import com.vkpdeveloper.ftw.helper.DateMathHelper
import com.vkpdeveloper.ftw.helper.DayOfWeekHelper
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.TimeZoneHelper
import java.text.DateFormat
import java.util.Date

/**
 * Answers the drawer already knows, given instantly and offline: sums,
 * currency, time zones, dates, and how long deep mode has run.
 */
internal object QuickAnswers {
    fun answer(context: Context, text: String): String? {
        val asked = question(text)
        if (Regex("how long (?:have i been|am i|i've been|i have been) (?:focused|focusing|in deep mode|in focus mode)").matches(asked))
            return focusTime(context)
        return compute(asked) { CurrencyHelper.parseAndConvert(it, context)?.label }
    }

    /** The parts that need no phone state, kept apart so they can be tested. */
    internal fun compute(asked: String, currency: (String) -> String? = { null }): String? {
        val sum = spokenMath(asked)
        Calculator.evaluate(sum)?.let {
            return "${pretty(it.expression)} = ${it.result}"
        }
        currency(asked)?.let { return it }
        TimeZoneHelper.parseAndConvert(asked)?.let {
            return "${it.inputTime} ${it.fromTz} is ${it.result} ${it.toTz}."
        }
        DayOfWeekHelper.evaluate(asked)?.let { return "${it.result}." }
        DateMathHelper.evaluate(asked)?.let { return "${it.result}." }
        return null
    }

    internal fun question(text: String): String =
        text.trim()
            .trimEnd('?', '.', '!')
            .lowercase()
            .replace(Regex("\\s+"), " ")
            .replace(Regex("^(?:hey )?(?:what is|what's|whats|how much is|calculate|convert|what day is|what day was|what time is)(?: it)? "), "")
            .trim()

    private fun spokenMath(asked: String): String =
        asked
            .replace(Regex("(?<=\\d),(?=\\d{3})"), "")
            .replace(Regex(" (?:times|multiplied by|x) "), " * ")
            .replace(Regex(" (?:divided by|over) "), " / ")
            .replace(" plus ", " + ")
            .replace(" minus ", " - ")
            .replace(Regex(" (?:to the power of|raised to) "), " ^ ")

    private fun pretty(expression: String) =
        expression.replace("*", "×").replace("/", "÷").replace(Regex("\\s+"), " ")

    private fun focusTime(context: Context): String {
        val prefs = Prefs(context)
        val since = prefs.deepModeStartedAt
        if (!DeepModeManager.isActive(context) || since <= 0L) return "Deep mode isn't on."
        val minutes = ((System.currentTimeMillis() - since) / 60_000).coerceAtLeast(0)
        val length =
            when {
                minutes < 1 -> "under a minute"
                minutes < 60 -> "$minutes ${if (minutes == 1L) "minute" else "minutes"}"
                else -> {
                    val hours = minutes / 60
                    val rest = minutes % 60
                    "$hours ${if (hours == 1L) "hour" else "hours"}" +
                        if (rest > 0) " $rest ${if (rest == 1L) "minute" else "minutes"}" else ""
                }
            }
        val start = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(since))
        return "Focused for $length, since $start."
    }
}

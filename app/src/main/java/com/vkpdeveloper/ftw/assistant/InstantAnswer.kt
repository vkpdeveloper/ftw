package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.helper.Calculator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/** The time, the date and simple sums, answered by the phone alone. Anything else goes to AI. */
internal object InstantAnswer {
    private val TIME =
        Regex("(?:(?:tell me|say|whats|what is) )?(?:(?:the|what) )?(?:(?:current|exact) )?time(?: (?:is it|it is))?(?: (?:now|right now))?")
    private val DATE =
        Regex(
            "(?:tell me |say )?(?:the |todays )date(?: today)?|" +
                "(?:whats|what is) (?:the |todays )?(?:date|day)(?: today)?|" +
                "(?:tell me )?(?:what|which) (?:date|day) (?:is it|it is|is today)(?: today)?|" +
                "(?:whats|what is) today"
        )
    private val ASKED = Regex("^(?:what's|whats|what is|how much is|calculate|work out|tell me) ", RegexOption.IGNORE_CASE)
    private const val NUMBER = "\\d+(?:\\.\\d+)?"
    /** "2026-12-24", "24/7" and "080-1234" are not sums unless someone asks. */
    private val DATE_OR_NUMBER = Regex("\\d+(?:[-/]\\d+)+")

    fun find(text: String, botName: String, now: Date): String? =
        AssistantCommandRouter.readings(text, botName).firstNotNullOfOrNull { asked ->
            val said = VoiceMatcher.normalize(asked.replace(Regex("['’]"), ""))
            when {
                // "What time" alone is the start of a longer question.
                said != "what time" && TIME.matches(said) -> "It's ${format("h:mm a", now)}."
                DATE.matches(said) -> "It's ${format("EEEE, d MMMM", now)}."
                else -> sum(asked)
            }
        }

    private fun format(pattern: String, now: Date) =
        SimpleDateFormat(pattern, Locale.ENGLISH).apply { timeZone = TimeZone.getDefault() }.format(now)

    private fun sum(asked: String): String? {
        val question = asked.replace(ASKED, "")
        val plain =
            AssistantCommandRouter.numbers(question.lowercase(Locale.ROOT))
                .replace(Regex("(?<=\\d),(?=\\d)"), "")
                .replace(Regex("($NUMBER) ?(?:%|percent|per cent) of ($NUMBER)"), "$1 / 100 * $2")
                .replace(Regex("\\bplus\\b"), "+")
                .replace(Regex("\\bminus\\b|−"), "-")
                // "5 into 6" is how a product is said in India.
                .replace(Regex("\\b(?:times|multiplied by|into)\\b|×|(?<=\\d) ?x ?(?=\\d)"), "*")
                .replace(Regex("\\bdivided by\\b|÷"), "/")
                .replace(Regex(" ?(?:=|\\bequals)$"), "")
                .trim()
        // The calculator reads % as a remainder, which is not what anyone means aloud.
        if ('%' in plain || !Calculator.isMathExpression(plain)) return null
        if (question == asked && DATE_OR_NUMBER.matches(plain)) return null
        val value = runCatching { Calculator.evaluateMath(plain) }.getOrNull()?.takeIf { it.isFinite() && abs(it) < 1e12 } ?: return null
        val shown = Calculator.evaluate(plain)?.result ?: return null
        val exact = shown.toDoubleOrNull()?.let { abs(it - value) < 1e-9 } == true
        return if (exact) "That's $shown." else "That's about $shown."
    }
}

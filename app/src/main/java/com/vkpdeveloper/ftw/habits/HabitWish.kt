package com.vkpdeveloper.ftw.habits

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.AiTier
import com.vkpdeveloper.ftw.briefs.LifeAi

/**
 * N91: "I want to drink more water" becomes a line in the habit syntax.
 * The model only writes the line; the same parser that reads typed lines
 * checks it, and the user still edits or saves it.
 */
object HabitWish {
    private const val INSTRUCTIONS =
        "Turn the wish into one habit line. Syntax: a short name (at most 24 letters), then optional words: " +
            "daily, weekdays, weekends, or day names like mon wed fri; by 9pm for a reminder; ask to note how it went. " +
            "Examples: \"I want to read more\" -> read 20 pages daily by 10pm. " +
            "\"get fit, gym three times a week\" -> gym mon wed fri by 8pm. Reply with the line only."

    /** Typed text that reads like a sentence rather than a habit line. */
    fun looksLikeWish(text: String): Boolean = text.trim().split(Regex("\\s+")).size >= 4

    suspend fun line(context: Context, wish: String, today: String): String? {
        if (!AiGate.allows(context, AiScope.TASKS)) return null
        val answer = LifeAi.text(context, "habit", INSTRUCTIONS, wish, AiSurface.TASKS, AiTier.QUICK, timeoutMs = 15_000L)
        val line = LifeAi.lines(answer, 1).firstOrNull()?.trim('"', '`', ' ', '.') ?: return null
        return line.takeIf { valid(it, today) }
    }

    fun valid(line: String, today: String): Boolean {
        val parsed = HabitLine.parse(line, today)
        return HabitDefinition.isValidName(parsed.name) && parsed.days.isNotEmpty()
    }
}

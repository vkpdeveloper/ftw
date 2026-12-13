package com.vkpdeveloper.ftw.chatgpt

import kotlin.math.abs

/**
 * Settings > Ponshi > Answers: the thinking levels named by what you get.
 * Advanced still has the model's own levels. Nothing new is stored: the
 * choice writes the same reasoning effort as before.
 */
enum class AnswerDepth(val label: String, private val effort: String) {
    QUICK("Quick", "low"),
    BALANCED("Balanced", "medium"),
    THOROUGH("Thorough", "high"),
    ;

    /**
     * The model's own level nearest to this one, for a model without low,
     * medium or high. On a tie Thorough takes the higher level, the others the lower.
     */
    fun effortFor(supported: List<String>): String {
        if (supported.isEmpty() || effort in supported) return effort
        val target = rank(effort)
        val distance = { level: String -> rank(level).let { if (it < 0) Int.MAX_VALUE else abs(it - target) } }
        val lean = { level: String -> if (this == THOROUGH) -rank(level) else rank(level) }
        return supported.minWithOrNull(compareBy<String> { distance(it) }.thenBy { lean(it) }) ?: effort
    }

    companion object {
        private val LADDER = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra")

        private fun rank(effort: String): Int = LADDER.indexOf(effort.lowercase())

        /** Which answer a saved level reads as; a level it doesn't know reads as Balanced. */
        fun of(effort: String): AnswerDepth {
            val rank = rank(effort)
            return when {
                rank < 0 -> BALANCED
                rank <= rank("low") -> QUICK
                rank >= rank("high") -> THOROUGH
                else -> BALANCED
            }
        }
    }
}

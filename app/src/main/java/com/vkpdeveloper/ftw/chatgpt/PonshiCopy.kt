package com.vkpdeveloper.ftw.chatgpt

import com.vkpdeveloper.ftw.ai.AiScope

/**
 * The line under an empty chat's starters: what Ponshi can read, from the
 * kinds of data still on in What Ponshi can use.
 */
internal fun canReadLine(botName: String, scopesOff: Set<AiScope>): String {
    val parts = buildList {
        if (AiScope.MONEY !in scopesOff) add("money")
        if (AiScope.TASKS !in scopesOff) {
            add("tasks")
            add("habits")
        }
        if (AiScope.USAGE !in scopesOff) add("screen time")
    }
    if (parts.isEmpty()) return "$botName can't read your money, tasks, habits or screen time."
    return "$botName can read your ${joinWithAnd(parts)}."
}

private fun joinWithAnd(parts: List<String>): String =
    if (parts.size == 1) parts.single() else parts.dropLast(1).joinToString(", ") + " and " + parts.last()

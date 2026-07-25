package com.vkpdeveloper.ftw.tasks

/**
 * Decides what to do with a line typed into the home composer.
 *
 * The overwhelmingly common case is someone typing one short task, and that
 * must never wait on the network. Only input that actually looks like a
 * description of a day — several clauses, or simply long — is worth a model
 * call. Everything in between is split locally on commas, which is both free
 * and predictable.
 */
sealed interface TaskInputPlan {
    /** Add verbatim, exactly as typed. */
    data class Single(val text: String) : TaskInputPlan

    /** Split locally on commas; no network. */
    data class LocalSplit(val texts: List<String>) : TaskInputPlan

    /** Hand to the model to turn into tasks, falling back to [fallback] if it fails. */
    data class AiSplit(val text: String, val fallback: List<String>) : TaskInputPlan
}

object TaskInputClassifier {

    /**
     * A line at or under this many words is treated as one task even when it
     * contains a comma — "call mom, then gym" is a single errand to most people,
     * and paying a round trip to discover that is a bad trade.
     */
    const val SIMPLE_WORD_LIMIT = 15

    /**
     * Past this many words the input reads as prose rather than a task, so it
     * goes to the model even with no commas at all ("today I need to finish the
     * deck and then head to the dentist before picking up the kids").
     */
    const val PROSE_WORD_LIMIT = 20

    /** Comma-separated fragments beyond this count clearly describe a day. */
    const val MANY_SEGMENTS = 3

    /**
     * @param aiAvailable whether the ChatGPT integration is connected and usable.
     *   When false the plan never contains [TaskInputPlan.AiSplit], so the
     *   composer behaves exactly as it did before this feature.
     */
    fun classify(raw: String, aiAvailable: Boolean): TaskInputPlan {
        val text = raw.trim()
        if (text.isEmpty()) return TaskInputPlan.Single(text)

        val segments = splitOnCommas(text)
        val words = wordCount(text)
        val hasCommas = segments.size > 1

        // Worth a model call only when the line reads like a description of a
        // day rather than a task: several clauses, or long enough to be prose.
        // Everything cheaper is handled locally, so the common case of typing
        // one task never touches the network.
        val worthAiCall = hasCommas && words > SIMPLE_WORD_LIMIT ||
            !hasCommas && words > PROSE_WORD_LIMIT

        return when {
            // The comma split is kept as the fallback so a failed or offline
            // call still lands something sensible instead of nothing.
            aiAvailable && worthAiCall ->
                TaskInputPlan.AiSplit(text, if (hasCommas) segments else listOf(text))
            // Commas are an explicit "these are separate things", and splitting
            // on them costs nothing — so it happens with or without the model.
            hasCommas -> TaskInputPlan.LocalSplit(segments)
            else -> TaskInputPlan.Single(text)
        }
    }

    /**
     * Comma-separated fragments, trimmed and emptied of blanks. A trailing
     * "and" on the last fragment ("x, y, and z") is dropped so the task doesn't
     * read as a sentence fragment.
     */
    fun splitOnCommas(text: String): List<String> =
        text.split(',')
            .map { it.trim().removePrefix("and ").removePrefix("then ").trim() }
            .filter { it.isNotEmpty() }

    fun wordCount(text: String): Int =
        text.split(WHITESPACE).count { it.isNotBlank() }

    private val WHITESPACE = Regex("""\s+""")
}

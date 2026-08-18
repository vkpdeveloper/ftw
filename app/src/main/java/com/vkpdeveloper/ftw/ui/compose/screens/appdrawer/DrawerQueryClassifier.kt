package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

internal object DrawerQueryClassifier {
    private val wordPattern = Regex("[\\p{L}\\p{N}']+")

    private val conversationalStarters = setOf(
        "what", "why", "how", "who", "where", "when", "which",
        "can", "could", "should", "would", "will",
        "do", "does", "did", "is", "are", "am", "was", "were",
        "have", "has", "had",
        "tell", "explain", "describe", "help", "write", "create", "draft",
        "summarize", "compare", "recommend", "suggest", "plan", "brainstorm",
        "translate", "define", "fix",
    )

    private val conversationalPronouns = setOf("i", "i'm", "me", "my", "you", "your")

    fun isConversationalPrompt(rawQuery: String): Boolean {
        val query = rawQuery.trim()
        val words = words(query)
        if (words.size < 2) return false

        return query.endsWith('?') ||
            words.first() in conversationalStarters ||
            words.any { it in conversationalPronouns } ||
            words.size >= 5
    }

    private fun words(query: String): List<String> = wordPattern
        .findAll(query.lowercase())
        .map { it.value }
        .toList()
}

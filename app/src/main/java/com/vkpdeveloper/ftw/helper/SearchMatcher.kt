package com.vkpdeveloper.ftw.helper

import java.text.Normalizer

object SearchMatcher {
    private val diacriticsRegex = Regex("\\p{InCombiningDiacriticalMarks}+")
    // Letters, digits and the combining marks Indic scripts write vowels with
    // (Devanagari "ि", "्"). Latin accents are gone by now, so "é" still meets "e".
    private val separatorsRegex = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    private val whitespaceRegex = Regex("\\s+")

    fun normalize(value: String): String {
        val normalized = Normalizer.normalize(value.lowercase().trim(), Normalizer.Form.NFD)
            .replace(diacriticsRegex, "")
            .replace(separatorsRegex, " ")
            .trim()
        return normalized.replace(whitespaceRegex, " ")
    }

    fun compact(value: String): String = normalize(value).replace(" ", "")

    fun tokens(value: String): List<String> = normalize(value)
        .split(" ")
        .filter { it.isNotBlank() }

    fun acronym(value: String): String = tokens(value)
        .mapNotNull { it.firstOrNull()?.toString() }
        .joinToString("")

    /**
     * [value] normalized once, for text matched on every keystroke (contact
     * names, command keywords) or a query matched against many candidates.
     */
    class Prepared(value: String) {
        val normalized: String = normalize(value)
        val compact: String = normalized.replace(" ", "")
        val tokens: List<String> = normalized.split(" ").filter { it.isNotBlank() }
        val acronym: String = tokens.mapNotNull { it.firstOrNull()?.toString() }.joinToString("")
    }

    fun matchScore(query: String, candidate: String): Int = matchScore(Prepared(query), Prepared(candidate))

    /**
     * [matchScore] for names that compete with each other in the drawer: a
     * whole word counts as a start, not above one, so usage decides between
     * Paytm and Google Pay for "pay" instead of the word winning outright.
     * Four letters or more with one typo ("whatsapo", "spotfy") still find
     * the name, below every real match.
     */
    fun nameScore(query: Prepared, candidate: Prepared): Int =
        when (val score = matchScore(query, candidate)) {
            WORD -> START
            0 -> if (oneTypoFrom(query, candidate)) TYPO else 0
            else -> score
        }

    const val TYPO = 60
    private const val WORD = 97
    private const val START = 95
    private const val TYPO_MIN_LETTERS = 4

    /**
     * True when [query] is one edit (a letter added, missing, wrong, or two
     * neighbours swapped) from the start of the name or of one of its words.
     */
    private fun oneTypoFrom(query: Prepared, candidate: Prepared): Boolean {
        val q = query.compact
        if (q.length < TYPO_MIN_LETTERS) return false
        val starts = candidate.tokens + candidate.compact
        return starts.any { word ->
            (q.length - 1..q.length + 1).any { n -> n <= word.length && withinOneEdit(q, word.substring(0, n)) }
        }
    }

    /** Damerau distance of at most one, without building the full table. */
    private fun withinOneEdit(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        return when {
            a.length == b.length ->
                a.regionMatches(i + 1, b, i + 1, a.length - i - 1) ||
                    (i + 1 < a.length && a[i] == b[i + 1] && a[i + 1] == b[i] && a.regionMatches(i + 2, b, i + 2, a.length - i - 2))
            a.length > b.length -> a.regionMatches(i + 1, b, i, b.length - i)
            else -> b.regionMatches(i + 1, a, i, a.length - i)
        }
    }

    fun matchScore(query: Prepared, candidate: Prepared): Int {
        val normalizedQuery = query.normalized
        if (normalizedQuery.isBlank()) return 0

        val normalizedCandidate = candidate.normalized
        if (normalizedCandidate.isBlank()) return 0

        val compactQuery = query.compact
        val compactCandidate = candidate.compact
        val candidateTokens = candidate.tokens
        val candidateAcronym = candidate.acronym

        return when {
            normalizedCandidate == normalizedQuery || compactCandidate == compactQuery -> 100
            candidateTokens.any { it == normalizedQuery } -> 97
            normalizedCandidate.startsWith(normalizedQuery) || compactCandidate.startsWith(compactQuery) -> 95
            candidateTokens.any { it.startsWith(normalizedQuery) } -> 90
            candidateAcronym == compactQuery -> 88
            candidateAcronym.startsWith(compactQuery) && compactQuery.length >= 2 -> 84
            normalizedCandidate.contains(normalizedQuery) || compactCandidate.contains(compactQuery) -> 72
            else -> 0
        }
    }
}

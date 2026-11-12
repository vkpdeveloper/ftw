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
     */
    fun nameScore(query: Prepared, candidate: Prepared): Int =
        matchScore(query, candidate).let { if (it == WORD) START else it }

    private const val WORD = 97
    private const val START = 95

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

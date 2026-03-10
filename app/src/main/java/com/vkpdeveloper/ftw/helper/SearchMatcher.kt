package com.vkpdeveloper.ftw.helper

import java.text.Normalizer

object SearchMatcher {
    private val diacriticsRegex = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val separatorsRegex = Regex("[^a-z0-9]+")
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

    fun matchScore(query: String, candidate: String): Int {
        val normalizedQuery = normalize(query)
        if (normalizedQuery.isBlank()) return 0

        val normalizedCandidate = normalize(candidate)
        if (normalizedCandidate.isBlank()) return 0

        val compactQuery = compact(query)
        val compactCandidate = compact(candidate)
        val candidateTokens = tokens(candidate)
        val candidateAcronym = acronym(candidate)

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

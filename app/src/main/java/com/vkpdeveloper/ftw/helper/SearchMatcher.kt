package com.vkpdeveloper.ftw.helper

import java.text.Normalizer

object SearchMatcher {
    private val diacriticsRegex = Regex("\\p{InCombiningDiacriticalMarks}+")
    // Letters, digits and the combining marks Indic scripts write vowels with
    // (Devanagari "ि", "्"). Latin accents are gone by now, so "é" still meets "e".
    private val separatorsRegex = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    private val whitespaceRegex = Regex("\\s+")

    fun normalize(value: String): String {
        val normalized = fold(value.lowercase().trim())
            .replace(separatorsRegex, " ")
            .trim()
        return normalized.replace(whitespaceRegex, " ")
    }

    /**
     * Accents off ("é" is "e") and the Latin letters that carry no accent to
     * strip spelled out, so "strasse" finds "Straße" and "oresund" "Øresund".
     * Case is kept: [parts] reads it.
     */
    private fun fold(value: String): String {
        val decomposed = Normalizer.normalize(value, Normalizer.Form.NFD).replace(diacriticsRegex, "")
        if (decomposed.none { it in LETTER_FOLDS }) return decomposed
        return buildString(decomposed.length + 2) {
            decomposed.forEach { ch -> append(LETTER_FOLDS[ch] ?: ch) }
        }
    }

    private val LETTER_FOLDS = mapOf(
        'ß' to "ss", 'æ' to "ae", 'Æ' to "AE", 'œ' to "oe", 'Œ' to "OE", 'ø' to "o", 'Ø' to "O",
        'ł' to "l", 'Ł' to "L", 'đ' to "d", 'Đ' to "D", 'ð' to "d", 'Ð' to "D", 'þ' to "th", 'Þ' to "TH", 'ı' to "i",
    )

    /** Splits a word where a small letter meets a capital or a letter meets a digit: "YouTube" is you + tube. */
    private val camelRegex = Regex("(?<=\\p{Ll})(?=\\p{Lu})|(?<=\\p{L})(?=\\p{N})|(?<=\\p{N})(?=\\p{L})")

    /**
     * The name's words, also split inside where its capitals say a new word
     * starts: "YouTube Music" is you, tube, music; "PhonePe" is phone, pe.
     * All capitals ("IRCTC") stay one part.
     */
    fun parts(value: String): List<String> = fold(value.trim())
        .split(separatorsRegex)
        .flatMap { it.split(camelRegex) }
        .map { it.lowercase() }
        .filter { it.isNotBlank() }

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
    class Prepared(private val value: String) {
        val normalized: String = normalize(value)
        val compact: String = normalized.replace(" ", "")
        val tokens: List<String> = normalized.split(" ").filter { it.isNotBlank() }
        val acronym: String = tokens.mapNotNull { it.firstOrNull()?.toString() }.joinToString("")

        /** Lowercased as typed, for text that is all symbols or emoji and normalizes to nothing. */
        val raw: String by lazy(LazyThreadSafetyMode.NONE) { value.trim().lowercase() }

        /** See [SearchMatcher.parts]. Only worked out when the quicker tiers missed. */
        val parts: List<String> by lazy(LazyThreadSafetyMode.NONE) { SearchMatcher.parts(value) }
        val partsAcronym: String by lazy(LazyThreadSafetyMode.NONE) { parts.joinToString("") { it.take(1) } }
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
        // All symbols or emoji ("🎵", "★"): match them as typed, inside the name.
        if (normalizedQuery.isBlank()) {
            return if (query.raw.isNotEmpty() && candidate.raw.contains(query.raw)) CONTAINS else 0
        }

        val normalizedCandidate = candidate.normalized
        if (normalizedCandidate.isBlank()) return 0

        val compactQuery = query.compact
        val compactCandidate = candidate.compact
        val candidateTokens = candidate.tokens
        val candidateAcronym = candidate.acronym

        return when {
            normalizedCandidate == normalizedQuery || compactCandidate == compactQuery -> 100
            candidateTokens.any { it == normalizedQuery } -> WORD
            normalizedCandidate.startsWith(normalizedQuery) || compactCandidate.startsWith(compactQuery) -> START
            candidateTokens.any { it.startsWith(normalizedQuery) } -> 90
            wordStartsInOrder(query.tokens, candidateTokens) -> WORDS_IN_ORDER
            candidateAcronym == compactQuery -> 88
            compactQuery.length >= 2 && candidate.partsAcronym == compactQuery -> 88
            compactQuery.length >= 2 && (candidateAcronym.startsWith(compactQuery) || candidate.partsAcronym.startsWith(compactQuery)) -> 84
            compactQuery.length >= 2 && startsAcrossParts(compactQuery, candidate.parts) -> ACROSS_PARTS
            wordStartsAnyOrder(query.tokens, candidateTokens) -> WORDS_ANY_ORDER
            normalizedCandidate.contains(normalizedQuery) || compactCandidate.contains(compactQuery) -> CONTAINS
            else -> 0
        }
    }

    /**
     * A result found by its name or by words that describe it: the name
     * scores as usual, a keyword ("flashlight" for Torch) no higher than a
     * word start, so an app named that still comes first.
     */
    fun scoreWithKeywords(query: Prepared, title: Prepared, keywords: List<Prepared>): Int =
        maxOf(matchScore(query, title), minOf(keywords.maxOfOrNull { matchScore(query, it) } ?: 0, KEYWORD_MAX))

    const val KEYWORD_MAX = 90
    const val WORDS_IN_ORDER = 89
    const val ACROSS_PARTS = 86
    const val WORDS_ANY_ORDER = 80
    const val CONTAINS = 72

    /** Two or more typed words, each starting a later word of the name: "goo ma" is Google Maps. */
    private fun wordStartsInOrder(query: List<String>, candidate: List<String>): Boolean {
        if (query.size < 2 || query.size > candidate.size) return false
        var at = 0
        for (word in query) {
            while (at < candidate.size && !candidate[at].startsWith(word)) at++
            if (at == candidate.size) return false
            at++
        }
        return true
    }

    /** The same, in any order: "maps google". Longer typed words pick first so "g" can't take Google from "goo". */
    private fun wordStartsAnyOrder(query: List<String>, candidate: List<String>): Boolean {
        if (query.size < 2 || query.size > candidate.size) return false
        val used = BooleanArray(candidate.size)
        for (word in query.sortedByDescending { it.length }) {
            val i = candidate.indices.firstOrNull { !used[it] && candidate[it].startsWith(word) } ?: return false
            used[i] = true
        }
        return true
    }

    /**
     * The typed letters run across two or more parts in a row, each piece
     * starting its part: "gpay" is G(oogle) + Pay, "ytmus" Y(ou) + T(ube) +
     * Mus(ic), "phpe" Ph(one) + Pe.
     */
    private fun startsAcrossParts(query: String, parts: List<String>): Boolean {
        if (parts.size < 2 || query.length > MAX_ACROSS_LETTERS || parts.size > MAX_ACROSS_PARTS) return false
        // Dead ends seen, so a name full of repeats can't blow up: (letter, part, pieces so far up to 2).
        val dead = BooleanArray((query.length + 1) * (parts.size + 1) * 3)
        fun from(at: Int, part: Int, pieces: Int): Boolean {
            if (at == query.length) return pieces >= 2
            if (part == parts.size) return false
            val key = (at * (parts.size + 1) + part) * 3 + minOf(pieces, 2)
            if (dead[key]) return false
            val word = parts[part]
            var n = minOf(word.length, query.length - at)
            while (n >= 1) {
                if (word.regionMatches(0, query, at, n) && from(at + n, part + 1, pieces + 1)) return true
                n--
            }
            dead[key] = true
            return false
        }
        return parts.indices.any { from(0, it, 0) }
    }

    private const val MAX_ACROSS_LETTERS = 24
    private const val MAX_ACROSS_PARTS = 10
}

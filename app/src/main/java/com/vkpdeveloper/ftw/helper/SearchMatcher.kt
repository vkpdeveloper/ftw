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
     * Kept ones are read by several searches at once, so nothing in it may
     * be lazy without [LazyThreadSafetyMode.PUBLICATION].
     */
    class Prepared(private val value: String) {
        val normalized: String = normalize(value)
        val compact: String = normalized.replace(" ", "")
        val tokens: List<String> = normalized.split(" ").filter { it.isNotBlank() }
        val acronym: String = tokens.mapNotNull { it.firstOrNull()?.toString() }.joinToString("")

        /** Lowercased as typed, for text that is all symbols or emoji and normalizes to nothing. */
        val raw: String by lazy(LazyThreadSafetyMode.PUBLICATION) { value.trim().lowercase() }

        /** See [SearchMatcher.parts]. Only worked out when the quicker tiers missed. */
        val parts: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) { SearchMatcher.parts(value) }
        val partsAcronym: String by lazy(LazyThreadSafetyMode.PUBLICATION) { parts.joinToString("") { it.take(1) } }

        /** Each word in Latin letters, Devanagari written out ("समाचार" samaachaar). */
        internal val latinTokens: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) { tokens.map(SearchSounds::toLatin) }

        /** Each word's consonants as it sounds, see [SearchSounds.skeleton]. Only worked out when the other tiers missed. */
        internal val skeletons: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
            tokens.map { SearchSounds.skeleton(SearchSounds.sound(it)) }
        }

        /** Some word is in Devanagari, so [latinTokens] differ from [tokens]. */
        internal val writtenOut: Boolean by lazy(LazyThreadSafetyMode.PUBLICATION) { latinTokens.indices.any { latinTokens[it] != tokens[it] } }

        /** Some word is long enough to match by how it sounds. */
        internal val soundable: Boolean by lazy(LazyThreadSafetyMode.PUBLICATION) { latinTokens.any { it.length >= SOUND_MIN_LETTERS } }

        /** A typed nickname spelled out ("ms teams" is microsoft teams), and the words it stands for. */
        internal val nickname: Pair<Prepared, List<String>>? by lazy(LazyThreadSafetyMode.PUBLICATION) { expandNickname(tokens) }

        /** What a Hindi word typed alone means in English ("ghadi" is clock, alarm). */
        internal val meanings: List<Prepared> by lazy(LazyThreadSafetyMode.PUBLICATION) {
            tokens.singleOrNull()?.let { word -> SearchSounds.meanings(word).map(::Prepared) }.orEmpty()
        }
    }

    fun matchScore(query: String, candidate: String): Int = matchScore(Prepared(query), Prepared(candidate))

    /**
     * [matchScore] for names that compete with each other in the drawer: a
     * whole word counts as a start, not above one, so usage decides between
     * Paytm and Google Pay for "pay" instead of the word winning outright.
     * Under the real matches come, in order: a nickname spelled out ("ms
     * teams"), shortened words ("mic tms"), Hindi typed in English for a
     * Devanagari name ("samachar"), one typo ("spotfy"), then the guesses:
     * one word shortened ("msg"), a Hindi word's meaning ("ghadi" Clock), a
     * name that sounds like it ("misho" Meesho) and two typos in one long
     * word ("calcylatpr"). Guesses score at or under [LOOSE]: show them only
     * when nothing better matched, see [dropLooseIfAnyStrong].
     */
    fun nameScore(query: Prepared, candidate: Prepared): Int {
        val score = when (val s = matchScore(query, candidate)) {
            WORD -> START
            else -> s
        }
        if (score >= NICKNAME) return score
        val nickname = nicknameScore(query, candidate)
        if (score > 0 || nickname > 0) return maxOf(score, nickname)
        return looseScore(query, candidate)
    }

    private fun looseScore(query: Prepared, candidate: Prepared): Int {
        if (query.compact.isEmpty() || candidate.compact.isEmpty()) return 0
        if (shortWordsInOrder(query.tokens, candidate.tokens)) return SHORT_FORMS
        val sound = soundScore(query, candidate)
        if (sound == ACROSS_SCRIPTS) return sound
        val typo = typoScore(query, candidate)
        return when {
            typo == TYPO -> TYPO
            abbreviates(query, candidate) -> ABBREVIATION
            meansName(query, candidate) -> HINDI_WORD
            sound > 0 -> sound
            else -> typo
        }
    }

    /** True when a score is a guess that should only show if nothing better matched. */
    fun isLoose(score: Int): Boolean = score in 1..LOOSE

    /**
     * [items] without their guesses when any of them really matched, so a
     * loose "sounds like" or two-typo hit never crowds a real one, nor stops
     * the one real result from opening by itself.
     */
    fun <T> dropLooseIfAnyStrong(items: List<T>, score: (T) -> Int): List<T> =
        if (items.any { score(it) > LOOSE }) items.filterNot { isLoose(score(it)) } else items

    const val NICKNAME = 88
    const val SHORT_FORMS = 85

    /** Hindi typed in English for a name written in Devanagari, or the other way round. */
    const val ACROSS_SCRIPTS = 66
    const val TYPO = 60

    /** Every score at or under this is a guess. */
    const val LOOSE = 58
    const val ABBREVIATION = 58
    const val HINDI_WORD = 57
    const val SOUNDS_LIKE = 56
    const val TWO_TYPOS = 55

    private const val WORD = 97
    private const val START = 95
    private const val TYPO_MIN_LETTERS = 4
    private const val TWO_TYPOS_MIN_LETTERS = 6
    private const val SOUND_MIN_LETTERS = 4

    /**
     * Nicknames no rule could work out from the name. The words they stand
     * for must all be words of the name: "twitter" finds X, not Xender.
     */
    private val NICKNAMES = mapOf(
        "ms" to "microsoft", "msft" to "microsoft", "fb" to "facebook", "ig" to "instagram",
        "tg" to "telegram", "twitter" to "x",
    )

    private fun expandNickname(tokens: List<String>): Pair<Prepared, List<String>>? {
        if (tokens.any { it in NICKNAMES }) {
            val stand = tokens.mapNotNull { NICKNAMES[it] }
            return Prepared(tokens.joinToString(" ") { NICKNAMES[it] ?: it }) to stand.flatMap { it.split(" ") }
        }
        // Typed joined: "msteams" is ms + teams.
        val word = tokens.singleOrNull() ?: return null
        val key = NICKNAMES.keys.filter { word.startsWith(it) && word.length - it.length >= 3 }.maxByOrNull { it.length } ?: return null
        val full = NICKNAMES.getValue(key)
        return Prepared("$full ${word.substring(key.length)}") to full.split(" ")
    }

    private fun nicknameScore(query: Prepared, candidate: Prepared): Int {
        val (expanded, words) = query.nickname ?: return 0
        if (!words.all { it in candidate.tokens }) return 0
        val score = matchScore(expanded, candidate)
        return if (score > 0) minOf(score, NICKNAME) else 0
    }

    /**
     * Two or more typed words in the name's order, each the start of its
     * word or that word shortened (its first letter, then letters from it in
     * order), at least one a start: "ms teams" for Microsoft Teams.
     */
    private fun shortWordsInOrder(query: List<String>, candidate: List<String>): Boolean {
        if (query.size < 2 || query.size > candidate.size) return false
        var at = 0
        var starts = 0
        var shortened = 0
        for (word in query) {
            while (at < candidate.size) {
                val name = candidate[at]
                if (name.startsWith(word)) { starts++; break }
                if (shortens(word, name)) { shortened++; break }
                at++
            }
            if (at == candidate.size) return false
            at++
        }
        return starts > 0 && shortened > 0
    }

    /** [short] is [word] with letters left out: same first letter, the rest in order ("msg" in messages). */
    private fun shortens(short: String, word: String): Boolean {
        if (short.length < 2 || short.length >= word.length || short[0] != word[0]) return false
        var at = 1
        for (i in 1 until short.length) {
            at = word.indexOf(short[i], at)
            if (at < 0) return false
            at++
        }
        return true
    }

    /** One typed word of three letters or more that shortens a word of the name: "msg", "stngs", "amzn". */
    private fun abbreviates(query: Prepared, candidate: Prepared): Boolean {
        val word = query.tokens.singleOrNull() ?: return false
        if (word.length < 3 || word.any { it.isDigit() }) return false
        return candidate.tokens.any { shortens(word, it) }
    }

    /** A Hindi word whose English meaning starts a word of the name: "ghadi" for Clock. */
    private fun meansName(query: Prepared, candidate: Prepared): Boolean =
        query.meanings.any { meaning -> meaning.tokens.all { m -> candidate.tokens.any { it.startsWith(m) } } }

    /**
     * Each typed word sounds like the start of a later word of the name, in
     * any spelling or script: "watsap" WhatsApp, "samachar" and "smachar"
     * हिन्दी समाचार, "व्हाट्सऐप" WhatsApp. A word in Devanagari is also found by
     * the start of it in Latin letters ("sama"). [ACROSS_SCRIPTS] when every
     * word was matched across Devanagari and Latin, else [SOUNDS_LIKE].
     */
    private fun soundScore(query: Prepared, candidate: Prepared): Int {
        val typed = query.tokens
        if (typed.isEmpty() || typed.size > candidate.tokens.size) return 0
        // Nothing long enough to sound out, and no Devanagari to read in Latin letters.
        if (!query.soundable && !candidate.writtenOut) return 0
        val typedLatin = query.latinTokens
        val names = candidate.latinTokens
        var across = true
        var sounded = false
        var at = 0
        for (i in typed.indices) {
            val typedWrittenOut = typedLatin[i] != typed[i]
            val sound = if (typedLatin[i].length >= SOUND_MIN_LETTERS) query.skeletons[i] else null
            val consonants = sound?.let(SearchSounds::consonants) ?: 0
            while (at < names.size) {
                val writtenOut = names[at] != candidate.tokens[at]
                // A word written the same in both ("24" in "samachar 24") just has to start its word.
                if (!writtenOut && !typedWrittenOut && candidate.tokens[at].startsWith(typed[i])) break
                val matched = (writtenOut && typedLatin[i].length >= 2 && SearchSounds.startsLike(names[at], typedLatin[i])) ||
                    (sound != null && consonants >= 2 && candidate.skeletons[at].let { name ->
                        // Two consonants say too little for a start ("ms" begins many names): the whole word then.
                        if (consonants >= 3) SearchSounds.startsLike(name, sound) else name.length == sound.length && SearchSounds.startsLike(name, sound)
                    })
                if (matched) {
                    sounded = true
                    if (writtenOut == typedWrittenOut) across = false
                    break
                }
                at++
            }
            if (at == names.size) return 0
            at++
        }
        return when {
            !sounded -> 0
            across -> ACROSS_SCRIPTS
            else -> SOUNDS_LIKE
        }
    }

    /**
     * [TYPO] when the typed letters are one edit (a letter added, missing,
     * wrong, or two neighbours swapped) from the start of the name or of one
     * of its words, or each of several typed words is that close to a later
     * word; [TWO_TYPOS] for two edits in one word of six letters or more
     * that starts with the right letter.
     */
    private fun typoScore(query: Prepared, candidate: Prepared): Int {
        val q = query.compact
        var twoEdits = false
        if (q.length >= TYPO_MIN_LETTERS) {
            // Two slips only inside one typed word: across words they find too much.
            val two = q.length >= TWO_TYPOS_MIN_LETTERS && query.tokens.size == 1
            fun near(word: String): Boolean {
                if (withinOneEditOfStart(q, word)) return true
                if (two && !twoEdits && word[0] == q[0] && prefixEdits(q, word, 2) <= 2) twoEdits = true
                return false
            }
            if (candidate.tokens.any(::near) || near(candidate.compact)) return TYPO
        }
        if (query.tokens.size >= 2 && wordsNearInOrder(query.tokens, candidate.tokens)) return TYPO
        return if (twoEdits) TWO_TYPOS else 0
    }

    /** [q] is one edit from the start of [word] (one letter shorter, as long, or one longer). */
    private fun withinOneEditOfStart(q: String, word: String): Boolean =
        (q.length - 1..q.length + 1).any { n -> n <= word.length && withinOneEdit(q, word.substring(0, n)) }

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

    /** Several typed words, each the start of a later word of the name or one edit from one: "gogle mpas". */
    private fun wordsNearInOrder(query: List<String>, candidate: List<String>): Boolean {
        if (query.size > candidate.size) return false
        var at = 0
        for (word in query) {
            while (at < candidate.size) {
                val name = candidate[at]
                if (name.startsWith(word)) break
                if (word.length >= TYPO_MIN_LETTERS && withinOneEditOfStart(word, name)) break
                at++
            }
            if (at == candidate.size) return false
            at++
        }
        return true
    }

    /**
     * The fewest edits (Damerau, neighbours swapped counting once) from [q]
     * to any start of [word] within [max] letters of its length, or more than
     * [max] when there is none. One table over the start of [word] only.
     */
    private fun prefixEdits(q: String, word: String, max: Int): Int {
        val m = q.length
        val n = minOf(word.length, m + max)
        if (n < m - max) return max + 1
        var prev2 = IntArray(n + 1)
        var prev = IntArray(n + 1) { it }
        var cur = IntArray(n + 1)
        var prevMin = 0
        for (i in 1..m) {
            cur[0] = i
            var rowMin = i
            for (j in 1..n) {
                val cost = if (q[i - 1] == word[j - 1]) 0 else 1
                var d = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (i > 1 && j > 1 && q[i - 1] == word[j - 2] && q[i - 2] == word[j - 1]) d = minOf(d, prev2[j - 2] + 1)
                cur[j] = d
                if (d < rowMin) rowMin = d
            }
            // Two rows past the limit: no later row can come back under it.
            if (rowMin > max && prevMin > max) return max + 1
            prevMin = rowMin
            val t = prev2; prev2 = prev; prev = cur; cur = t
        }
        var best = max + 1
        for (j in maxOf(0, m - max)..n) if (prev[j] < best) best = prev[j]
        return best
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

package com.vkpdeveloper.ftw.assistant

import java.text.Normalizer
import java.util.Locale

/** Lexical similarity, not a probability that speech was understood correctly. */
internal object VoiceMatcher {
    /** Below this, a name is not offered at all: "call mom" must not suggest Alex. */
    const val MIN_SCORE = 35

    /** Only names this close to the best one are offered next to it. */
    private const val NEAR_BEST = 20

    /** Above this, and with no tie, a single match is taken as meant. */
    const val CONFIDENT_SCORE = 50

    fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKD)
            .lowercase(Locale.ROOT)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    fun score(query: String, name: String): Int {
        val a = normalize(query).take(160)
        val b = normalize(name).take(160)
        if (a.isBlank() || b.isBlank()) return 0
        if (a == b || a.replace(" ", "") == b.replace(" ", "")) return 100
        val words = b.split(' ')
        if (a in words) return 95
        if (a.length >= 2 && a == words.joinToString("") { it.take(1) }) return 90
        return similarity(a.replace(" ", ""), b.replace(" ", ""))
    }

    /**
     * The real candidates among scored names, best first: at least [MIN_SCORE]
     * and within [NEAR_BEST] of the best. Empty when nothing is close enough.
     */
    fun <T> shortlist(scored: List<Pair<T, Int>>, limit: Int = 3): List<Pair<T, Int>> {
        val best = scored.maxOfOrNull { it.second } ?: return emptyList()
        if (best < MIN_SCORE) return emptyList()
        return scored
            .filter { it.second >= MIN_SCORE && it.second >= best - NEAR_BEST }
            .sortedByDescending { it.second }
            .take(limit)
    }

    /** One clear winner: confident, and no other candidate with the same score. */
    fun <T> confident(shortlist: List<Pair<T, Int>>): T? {
        val best = shortlist.firstOrNull() ?: return null
        if (best.second <= CONFIDENT_SCORE) return null
        return best.first.takeIf { shortlist.count { it.second == best.second } == 1 }
    }

    private fun similarity(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val row = IntArray(b.length + 1)
            row[0] = i + 1
            for (j in b.indices) {
                row[j + 1] =
                    minOf(
                        row[j] + 1,
                        previous[j + 1] + 1,
                        previous[j] + if (a[i] == b[j]) 0 else 1,
                    )
            }
            previous = row
        }
        return ((1.0 - previous[b.length].toDouble() / maxOf(a.length, b.length)) * 100).toInt()
    }
}

package com.vkpdeveloper.ftw.ranker

import com.vkpdeveloper.ftw.helper.SearchMatcher
import kotlin.math.ln
import kotlin.math.pow

/** Every count search learns from halves over two weeks, so old habits fade. */
object Fade {
    const val HALF_LIFE_MS = 14L * 24 * 60 * 60 * 1000

    /** What a count stored at [fromMs] is worth at [toMs]. */
    fun factor(fromMs: Long, toMs: Long): Double =
        if (toMs <= fromMs) 1.0 else 0.5.pow((toMs - fromMs).toDouble() / HALF_LIFE_MS)
}

/**
 * The usage numbers search ranks with, faded to the moment the drawer opened.
 * Pure Kotlin, so the replay harness runs this exact code.
 *
 * - [opens]: item id to faded opens.
 * - [lifts]: one map per signal about right now (this part of the day,
 *   right after the last open), each item id to its faded opens in that
 *   same situation.
 * - [prefixes]: normalized query to item id to faded picks after typing it.
 *   The empty id counts searches given up on.
 */
class UsageSnapshot(
    private val opens: Map<String, Double>,
    private val lifts: List<Map<String, Double>> = emptyList(),
    private val prefixes: Map<String, Map<String, Double>> = emptyMap(),
) {
    private val total = opens.values.sum()
    private val known = opens.size.coerceAtLeast(1)
    private val liftTotals = lifts.map { it.values.sum() }
    private val prefixTotals = HashMap<String, Double>()

    /**
     * log P(item) plus, for each signal, log of how much likelier the item is
     * right now than usual. Smoothed shares, so one night launch stays small.
     */
    fun score(itemId: String, query: String = ""): Double = scoreByKey(itemId, prefixKey(query))

    private fun scoreByKey(itemId: String, key: String?): Double {
        val base = ((opens[itemId] ?: 0.0) + PRIOR) / (total + PRIOR * known)
        var score = ln(base)
        lifts.forEachIndexed { i, lift ->
            val now = ((lift[itemId] ?: 0.0) + K * base) / (liftTotals[i] + K)
            score += ln(now / base)
        }
        return score + ln(1 + (key?.let { prefixes[it]?.get(itemId) } ?: 0.0))
    }

    /** True when this exact query has ended on [itemId] most of the time lately. */
    fun learnedTop(query: String, itemId: String): Boolean = learnedTopByKey(prefixKey(query), itemId)

    private fun learnedTopByKey(key: String?, itemId: String): Boolean {
        if (key == null) return false
        val row = prefixes[key] ?: return false
        val mine = row[itemId] ?: return false
        val all = prefixTotals.getOrPut(key) { row.values.sum() }
        return mine >= LEARNED_MIN && mine / all >= LEARNED_SHARE
    }

    /**
     * Tiers stay in charge and usage only orders inside a tier, except that a
     * query you keep finishing on the same item puts it first.
     */
    fun <T> order(items: List<T>, query: String, id: (T) -> String?, tier: (T) -> Int, tieBreak: Comparator<T>): List<T> {
        class Scored(val item: T, val tier: Int, val score: Double)
        val key = prefixKey(query)
        val scored = items.map { item ->
            val itemId = id(item)
            val top = itemId != null && learnedTopByKey(key, itemId)
            Scored(item, if (top) maxOf(tier(item), LEARNED_TIER) else tier(item), itemId?.let { scoreByKey(it, key) } ?: UNKNOWN)
        }
        return scored.sortedWith(
            compareByDescending<Scored> { it.tier }
                .thenByDescending { it.score }
                .then { a, b -> tieBreak.compare(a.item, b.item) }
        ).map { it.item }
    }

    /** The [count] items most likely next, by usage alone, from [candidates]. */
    fun best(candidates: Collection<String>, count: Int): List<String> =
        candidates.filter { (opens[it] ?: 0.0) > 0.0 }
            .map { it to scoreByKey(it, key = null) }
            .sortedByDescending { it.second }
            .take(count)
            .map { it.first }

    companion object {
        /** Smoothing toward the item's usual share; 2 picks' worth. */
        private const val K = 2.0
        private const val PRIOR = 0.01
        private const val UNKNOWN = -1e9

        /** Above every match tier, below a pin. */
        const val LEARNED_TIER = 1000
        private const val LEARNED_MIN = 1.5
        private const val LEARNED_SHARE = 0.6

        /** Longest prefix remembered. Short on purpose: it is typed text. */
        const val MAX_PREFIX = 3

        val EMPTY = UsageSnapshot(emptyMap())

        /** The query as prefixes are stored: normalized, or null when too long to be one. */
        fun prefixKey(query: String): String? =
            SearchMatcher.normalize(query).takeIf { it.isNotEmpty() && it.length <= MAX_PREFIX }

        /** Every remembered prefix of [query]: "ma" learns from a pick after "map". */
        fun prefixesOf(query: String): List<String> {
            val normalized = SearchMatcher.normalize(query)
            return (1..minOf(normalized.length, MAX_PREFIX))
                .map { normalized.take(it).trimEnd() }
                .filter { it.isNotEmpty() }
                .distinct()
        }
    }
}

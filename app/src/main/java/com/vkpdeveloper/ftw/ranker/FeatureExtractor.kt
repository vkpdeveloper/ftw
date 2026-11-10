package com.vkpdeveloper.ftw.ranker

import kotlin.math.min

/**
 * Builds an 8-element FloatArray for each DrawerItem, all values in [0, 1].
 *
 * Feature index:
 *  0 – Query match score     (fuzzy match ratio)
 *  1 – Open count            (normalized by max in current list)
 *  2 – Recency               (MRU position, 1=most recent)
 *  3 – Is work profile       (binary, apps only)
 *  4 – Is contact            (binary)
 *  5 – Is smart result       (binary)
 *  6 – Transition score      (how often item follows last-opened item)
 *  7 – Query length          (normalized, capped at 20 chars)
 *
 * Called once per visible item per keystroke, so per-query work is cached
 * and MRU lookups go through a map.
 */
class FeatureExtractor(
    private val openCountOf: (packageName: String) -> Int,
    mruList: List<String>,
    private val transitionScores: Map<String, Float>,  // itemId → normalized score
    private val maxOpenCount: Int
) {
    private val mruSize = mruList.size
    private val mruIndex: Map<String, Int> = HashMap<String, Int>(mruList.size * 2).apply {
        mruList.forEachIndexed { i, id -> putIfAbsent(id, i) }
    }

    private var cachedQuery: String? = null
    private var queryLower = ""
    private var queryChars: Set<Char> = emptySet()

    fun extract(item: DrawerItem, query: String): FloatArray {
        return floatArrayOf(
            queryMatch(query, item.label),
            openCount(item),
            recency(item.itemId),
            isWorkProfile(item),
            isContact(item),
            isSmartResult(item),
            transitionScore(item.itemId),
            queryLength(query)
        )
    }

    // ── Individual features ───────────────────────────────────────────────

    private fun queryMatch(query: String, label: String): Float {
        if (query.isBlank()) return 0f
        if (query != cachedQuery) {
            cachedQuery = query
            queryLower = query.trim().lowercase()
            queryChars = queryLower.toSet()
        }
        val q = queryLower
        val l = label.lowercase()
        if (l == q) return 1f
        if (l.startsWith(q)) return 0.9f
        if (l.contains(q)) return 0.7f
        // character overlap ratio
        val overlap = queryChars.count { l.indexOf(it) >= 0 }.toFloat()
        return min(1f, overlap / q.length.coerceAtLeast(1))
    }

    private fun openCount(item: DrawerItem): Float {
        if (maxOpenCount == 0) return 0f
        val count = when (item) {
            is DrawerItem.App -> openCountOf(item.packageName)
            else -> 0
        }
        return min(1f, count.toFloat() / maxOpenCount)
    }

    private fun recency(itemId: String): Float {
        val idx = mruIndex[itemId] ?: return 0f
        return 1f - (idx.toFloat() / mruSize.coerceAtLeast(1))
    }

    private fun isWorkProfile(item: DrawerItem): Float =
        if (item is DrawerItem.App && item.isWorkProfile) 1f else 0f

    private fun isContact(item: DrawerItem): Float =
        if (item is DrawerItem.Contact) 1f else 0f

    private fun isSmartResult(item: DrawerItem): Float =
        if (item is DrawerItem.SmartResult) 1f else 0f

    private fun transitionScore(itemId: String): Float =
        transitionScores[itemId] ?: 0f

    private fun queryLength(query: String): Float =
        min(1f, query.trim().length / 20f)
}

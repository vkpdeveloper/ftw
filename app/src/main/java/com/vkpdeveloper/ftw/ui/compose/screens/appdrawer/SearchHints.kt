package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import com.vkpdeveloper.ftw.data.EnterKey
import com.vkpdeveloper.ftw.data.SearchType

/**
 * The search field's placeholder for new installs: a different "Try: …"
 * example each time search opens, for the first [DAYS] days. Only examples
 * whose search type is on are offered, so each one works when typed.
 */
internal object SearchHints {
    const val DAYS = 14
    private const val DAY_MS = 24L * 60 * 60 * 1000

    fun examples(off: Set<SearchType>, key: EnterKey): List<String> = buildList {
        if (SearchType.CURRENCY !in off) add("Try: 12 usd in inr")
        // Typed amount first: "220 coffee" is what Enter logs as a spend.
        if (key == EnterKey.SMART && SearchType.SPEND_ON_ENTER !in off) add("Try: 220 coffee")
        if (SearchType.CONTROLS !in off) add("Try: dnd on")
        if (SearchType.TIME_ZONES !in off) add("Try: 9:30 in tokyo")
    }

    /**
     * The example for this open, or null for the plain "Search". [firstOpenAt]
     * is when the app was first opened (0 when unknown, which counts as new);
     * [index] counts the opens that showed one.
     */
    fun pick(index: Int, firstOpenAt: Long, now: Long, off: Set<SearchType>, key: EnterKey): String? {
        if (firstOpenAt > 0L && now - firstOpenAt >= DAYS * DAY_MS) return null
        val examples = examples(off, key)
        if (examples.isEmpty()) return null
        return examples[Math.floorMod(index, examples.size)]
    }
}

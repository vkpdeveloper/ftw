package com.vkpdeveloper.ftw.notifications

/** The rules for "Show notifications only in the shade". [NotificationHider] does the hiding. */
object ShadeHiding {

    /**
     * Each hide is a snooze this long. FTW brings them back itself whenever
     * the shade opens; this is only the longest they stay away if it can't
     * (notification access taken away, FTW uninstalled). Kept long because a
     * notification back from a snooze alerts like a new one.
     */
    const val HIDE_MS = 12 * 60 * 60_000L

    /**
     * Everything except what is ongoing, FTW's own, SMS codes and Android's
     * automatic summaries, which it drops once their children are gone.
     */
    fun decide(shown: List<DndHiding.Shown>, ownPackage: String): List<String> =
        DndHiding.keepingGroups(shown) { n ->
            !n.sticky && !n.showsCode && !n.isAutoSummary && n.packageName != ownPackage
        }
}

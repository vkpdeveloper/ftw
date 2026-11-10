package com.vkpdeveloper.ftw.ranker

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One [NeuralRanker] per process, loaded on IO the first time the drawer
 * needs it. Training runs on this scope too, so it finishes even though the
 * drawer closes the moment an app is picked.
 */
object RankerStore {
    private const val PREFS = "neural_ranker"
    private const val PREF_LAST_PRUNE = "neural_last_prune"
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val KEEP_EVENTS_MS = 90L * DAY_MS

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loadLock = Mutex()

    @Volatile
    private var ranker: NeuralRanker? = null

    suspend fun ranker(context: Context): NeuralRanker {
        ranker?.let { return it }
        return loadLock.withLock {
            ranker ?: NeuralRanker(context.applicationContext.filesDir.resolve("neural_ranker_weights.bin"))
                .also { ranker = it }
        }
    }

    fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)

    /** Drops selection events older than 90 days, at most once a day. */
    suspend fun pruneIfDue(context: Context, now: Long = System.currentTimeMillis()) {
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (now - sp.getLong(PREF_LAST_PRUNE, 0L) < DAY_MS) return
        RankerDatabase.getInstance(context).selectionEventDao().pruneOlderThan(now - KEEP_EVENTS_MS)
        sp.edit().putLong(PREF_LAST_PRUNE, now).apply()
    }
}

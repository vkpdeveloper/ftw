package com.vkpdeveloper.ftw.habits

import android.content.Context
import android.util.Log
import com.vkpdeveloper.ftw.config.AppConfigStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.CopyOnWriteArrayList

/**
 * In-memory cache of [HabitDefinition]s loaded from `config.json`.
 *
 * Modeled exactly on `WorkflowRegistry`. The home screen and the Habits
 * settings page read from [snapshot] without any I/O on the hot path; writes
 * go through [replaceAll] which round-trips through [AppConfigStore.saveHabits].
 *
 * The cache is rebuilt explicitly on:
 *  - app start (via [warmUp])
 *  - editor save (via [replaceAll])
 *  - config refresh (via [reload])
 */
object HabitsRegistry {

    private const val TAG = "HabitsRegistry"

    private val cache = CopyOnWriteArrayList<HabitDefinition>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /**
     * Serialises every mutation of [cache]. Without this, two concurrent
     * `reload`s (e.g. `warmUp` racing `AppConfigStore.refreshIfChanged` at
     * app start) can interleave their `clear()` + `addAll()` calls and
     * produce duplicate entries — the home screen then renders the same
     * habit twice until the next uncontended reload wins.
     */
    private val mutex = Mutex()

    @Volatile
    private var loaded: Boolean = false

    val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** Sorted list of all habits, enabled and disabled. */
    fun snapshot(): List<HabitDefinition> = cache.toList().sortedBy { it.order }

    /** Display order of currently-enabled habits, for the home day-sentence. */
    fun enabledOrdered(): List<HabitDefinition> = snapshot().filter { it.enabled }

    fun byId(id: String): HabitDefinition? = cache.firstOrNull { it.id == id }

    /** Best-effort eager load. Safe to call repeatedly. */
    fun warmUp(context: Context) {
        scope.launch { reload(context) }
    }

    suspend fun reload(context: Context) {
        val config = runCatching { AppConfigStore.loadHabitsOnly(context) }
            .onFailure { Log.w(TAG, "Failed to load habits", it) }
            .getOrNull()
            ?: HabitsConfig()
        mutex.withLock {
            cache.clear()
            cache.addAll(config.items)
            loaded = true
        }
        Log.i(TAG, "Loaded ${cache.size} habits")
        notifyChanged()
    }

    /**
     * Persist a new full list (preserving disabled habits) and update the
     * cache atomically. Returns false only if disk write failed (Root not
     * picked, etc.) — caller should surface a toast.
     */
    suspend fun replaceAll(context: Context, habits: List<HabitDefinition>): Boolean {
        // Re-stamp `order` to match list position so callers don't have to
        // worry about it.
        val ordered = habits.mapIndexed { idx, h -> h.copy(order = idx) }
        val ok = AppConfigStore.saveHabits(context, HabitsConfig(ordered))
        if (ok) {
            mutex.withLock {
                cache.clear()
                cache.addAll(ordered)
                loaded = true
            }
            notifyChanged()
        }
        return ok
    }

    private fun notifyChanged() {
        listeners.forEach { runCatching { it.invoke() } }
    }
}

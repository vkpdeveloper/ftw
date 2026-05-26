package com.vkpdeveloper.ftw.agentic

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
 * In-memory cache of workflows loaded from `config.json`. Trigger receivers
 * call [workflowsFor] to find matches without doing any I/O on the hot path.
 *
 * The cache is rebuilt explicitly on:
 *  - app start (via [warmUp])
 *  - workflow editor save (via [replaceAll])
 *  - config refresh (via [reload])
 */
object WorkflowRegistry {

    private const val TAG = "WorkflowRegistry"

    private val cache = CopyOnWriteArrayList<Workflow>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /**
     * Serialises every mutation of [cache]. Without this, two concurrent
     * cache rewrites (e.g. `warmUp` racing `AppConfigStore.refresh`) can
     * interleave their `clear()` + `addAll()` calls and produce duplicate
     * entries that survive until the next uncontended reload.
     */
    private val mutex = Mutex()

    @Volatile
    private var loaded: Boolean = false

    val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun snapshot(): List<Workflow> = cache.toList()

    fun byId(context: Context, id: String): Workflow? {
        if (!loaded) {
            // First lookup after process death — block briefly and load synchronously.
            kotlinx.coroutines.runBlocking { reload(context) }
        }
        return cache.firstOrNull { it.id == id }
    }

    fun workflowsFor(predicate: (Workflow) -> Boolean): List<Workflow> =
        cache.filter { it.enabled && predicate(it) }

    /** Best-effort eager load. Safe to call repeatedly. */
    fun warmUp(context: Context) {
        scope.launch { reload(context) }
    }

    suspend fun reload(context: Context) {
        val config = runCatching { AppConfigStore.loadWorkflowsOnly(context) }
            .onFailure { Log.w(TAG, "Failed to load workflows", it) }
            .getOrNull()
            ?: WorkflowsConfig()
        mutex.withLock {
            cache.clear()
            cache.addAll(config.workflows)
            loaded = true
        }
        Log.i(TAG, "Loaded ${cache.size} workflows")
        notifyChanged()
    }

    /** Persist a new full list and update cache in one shot. */
    suspend fun replaceAll(context: Context, workflows: List<Workflow>): Boolean {
        val ok = AppConfigStore.saveWorkflows(context, WorkflowsConfig(workflows))
        if (ok) {
            mutex.withLock {
                cache.clear()
                cache.addAll(workflows)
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

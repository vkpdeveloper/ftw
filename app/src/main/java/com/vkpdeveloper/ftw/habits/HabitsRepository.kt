package com.vkpdeveloper.ftw.habits

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/**
 * Glue between the [HabitsRegistry] (definitions in `config.json`) and the
 * Room layer (per-day check-ins + per-habit runtime state). Owns the
 * Rule-Z evaluation pass, the tap-to-mark-done flow, and the trigger that
 * mirrors Room into `<root>/habit.json`.
 *
 * Storage split (per AGENTS.md rule 7):
 *  - Definitions (name, startDate, enabled, order) → `config.json`
 *  - Per-day events + runtime state → Room → mirrored to `habit.json`
 */
class HabitsRepository(private val context: Context) {

    private val db = HabitsDatabase.getInstance(context)
    private val dao get() = db.habitsDao()

    /**
     * Apply Rule-Z rollover for [habitId] up to [today], persisting any
     * graced check-ins and runtime updates, and return the display state.
     *
     * Idempotent — calling twice without a new tap or a new day in between
     * results in the same state and no extra writes.
     */
    suspend fun evaluate(
        habitId: String,
        today: String = HabitDay.today(),
    ): HabitDisplayState? {
        val habit = HabitsRegistry.byId(habitId) ?: return null
        val runtime = dao.runtime(habitId)
        val checkIns = dao.checkIns(habitId)
        val result = StreakCalculator.evaluate(habit, runtime, checkIns, today)

        // Commit only if anything changed.
        val runtimeChanged = runtime != result.runtime
        if (result.newCheckIns.isNotEmpty()) {
            dao.upsertCheckIns(result.newCheckIns)
        }
        if (runtimeChanged) {
            dao.upsertRuntime(result.runtime)
        }
        if (result.newCheckIns.isNotEmpty() || runtimeChanged) {
            scheduleMirror()
        }
        return result.display
    }

    /**
     * Evaluate every enabled habit. Used by the daily 4 AM rollover worker
     * and on app start, so a user that left the app open for two days finds
     * yesterday's grace already applied when they look at home.
     */
    suspend fun evaluateAll(today: String = HabitDay.today()): List<Pair<HabitDefinition, HabitDisplayState>> {
        val habits = HabitsRegistry.enabledOrdered()
        return habits.mapNotNull { h ->
            val display = evaluate(h.id, today) ?: return@mapNotNull null
            h to display
        }
    }

    /**
     * Record today as TAPPED for [habitId]. Preconditions are checked via
     * [StreakCalculator.evaluate] — taps before [HabitDefinition.startDate]
     * or duplicates within the same habit-day are silently ignored.
     *
     * Returns the display state after the tap, or null if the habit isn't
     * enabled / doesn't exist / isn't tappable today.
     */
    suspend fun markToday(
        habitId: String,
        today: String = HabitDay.today(),
        now: Long = System.currentTimeMillis(),
    ): HabitDisplayState? {
        // Make sure runtime/grace are caught up to "today" first.
        val pre = evaluate(habitId, today) ?: return null
        if (!pre.canTapToday) return pre

        dao.upsertCheckIn(
            HabitCheckInEntity(
                habitId = habitId,
                date = today,
                type = HabitCheckInEntity.TYPE_TAPPED,
                createdAt = now,
            )
        )
        scheduleMirror()
        // Re-evaluate to recompute streak / cycleDay including today.
        return evaluate(habitId, today)
    }

    suspend fun unmarkToday(
        habitId: String,
        today: String = HabitDay.today(),
    ): HabitDisplayState? {
        val existing = dao.checkIn(habitId, today) ?: return evaluate(habitId, today)
        if (existing.type != HabitCheckInEntity.TYPE_TAPPED) return evaluate(habitId, today)
        dao.deleteCheckIn(habitId, today)
        scheduleMirror()
        return evaluate(habitId, today)
    }

    /**
     * Reverse of [scheduleMirror]: read `<root>/habit.json` and load its
     * check-ins + runtime into Room verbatim, so a hand-edited (or synced)
     * file becomes the source of truth. Existing Room rows are wiped first.
     *
     * Runtime (including `lastEvaluatedDate`) is imported as-is and we do NOT
     * re-mirror or re-evaluate here — that way the next [evaluate] won't
     * re-walk already-settled days and re-materialise graced rows the user
     * removed in the file. Returns false if no Root / file is unavailable.
     */
    suspend fun importFromDisk(): Boolean {
        val prefs = Prefs(context)
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return false
        val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUri)) ?: return false
        val file = root.findFile(HabitsSyncWorker.FILE_NAME)?.takeIf { it.isFile } ?: return false
        val text = runCatching {
            context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return false
        val habits = runCatching { JSONObject(text).optJSONArray("habits") }.getOrNull() ?: return false

        val knownIds = HabitsRegistry.snapshot().map { it.id }.toSet()
        dao.deleteAllCheckIns()
        dao.deleteAllRuntime()
        for (i in 0 until habits.length()) {
            val h = habits.optJSONObject(i) ?: continue
            val id = h.optString("id").takeIf { it.isNotBlank() && it in knownIds } ?: continue
            val cycleStart = h.optString("cycleStartDate").takeIf { it.isNotBlank() && it != "null" }
            val lastEval = h.optString("lastEvaluatedDate").takeIf { it.isNotBlank() && it != "null" }
            dao.upsertRuntime(
                HabitRuntimeEntity(
                    habitId = id,
                    cycleStartDate = cycleStart,
                    graceUsedInCycle = h.optBoolean("graceUsedInCycle", false),
                    lastEvaluatedDate = lastEval,
                    updatedAt = System.currentTimeMillis(),
                )
            )
            val checkIns = h.optJSONArray("checkIns") ?: continue
            val rows = (0 until checkIns.length()).mapNotNull { j ->
                val c = checkIns.optJSONObject(j) ?: return@mapNotNull null
                val date = c.optString("date").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                HabitCheckInEntity(
                    habitId = id,
                    date = date,
                    type = c.optString("type", HabitCheckInEntity.TYPE_TAPPED),
                    createdAt = c.optLong("createdAt", System.currentTimeMillis()),
                )
            }
            if (rows.isNotEmpty()) dao.upsertCheckIns(rows)
        }
        return true
    }

    /**
     * Wipe Room rows for habits that no longer exist in the registry (deleted
     * by the user). Disabled habits keep their data.
     */
    suspend fun pruneOrphans() {
        val knownIds = HabitsRegistry.snapshot().map { it.id }.toSet()
        val orphanRuntime = dao.allRuntime().map { it.habitId } - knownIds
        for (id in orphanRuntime) {
            dao.deleteRuntime(id)
            dao.deleteCheckIns(id)
        }
        if (orphanRuntime.isNotEmpty()) scheduleMirror()
    }

    /**
     * Pre-load the snapshot for the home day-sentence. Returns the cached
     * pre-evaluation display state for every habit that is enabled, has
     * already started ([HabitDefinition.startDate] in the past or today),
     * and is scheduled for today's weekday ([HabitDefinition.daysOfWeek]).
     * Pair the result with [observeChangeTicks] to know when to recompute.
     */
    suspend fun snapshotForHome(today: String = HabitDay.today()): List<HabitOnHome> {
        val todayWeekday = HabitDay.isoWeekday(today)
        return evaluateAll(today)
            .filter { (def, _) ->
                today >= def.startDate && todayWeekday in def.daysOfWeek
            }
            .map { (def, state) ->
                HabitOnHome(definition = def, display = state)
            }
    }

    /**
     * Wipe runtime + every check-in for [habitId] so the next evaluation
     * starts a fresh cycle. Used by the editor when the user changes
     * [HabitDefinition.daysOfWeek] mid-cycle — translating partial cycles
     * across schedules produces confusing streak counts, so we restart.
     */
    suspend fun resetCycle(habitId: String) {
        dao.deleteCheckIns(habitId)
        dao.deleteRuntime(habitId)
        scheduleMirror()
    }

    /**
     * Emits whenever any check-in changes. The home screen recomputes its
     * day-sentence on every emission. Distinct-only to avoid redundant
     * repaints.
     */
    fun observeChangeTicks(): Flow<Long> =
        dao.observeLatestCheckInTimestamp()
            .map { it ?: 0L }
            .distinctUntilChanged()

    private fun scheduleMirror() {
        val req = OneTimeWorkRequestBuilder<HabitsSyncWorker>().build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork("habits-sync", ExistingWorkPolicy.REPLACE, req)
    }
}

/**
 * Display tuple for a single habit on the home day-sentence.
 */
data class HabitOnHome(
    val definition: HabitDefinition,
    val display: HabitDisplayState,
)

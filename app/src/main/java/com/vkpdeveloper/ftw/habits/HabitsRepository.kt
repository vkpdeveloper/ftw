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

    /**
     * Attach a "How did it go?" note to an existing TAPPED check-in. No-op
     * when the day hasn't been marked (e.g. the user unmarked while the
     * dialog was open) or the note is blank.
     */
    suspend fun saveHowItWentNote(
        habitId: String,
        note: String,
        today: String = HabitDay.today(),
    ) {
        val trimmed = note.trim()
        if (trimmed.isEmpty()) return
        val existing = dao.checkIn(habitId, today) ?: return
        if (existing.type != HabitCheckInEntity.TYPE_TAPPED) return
        dao.updateCheckInNote(habitId, today, trimmed)
        scheduleMirror()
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
     * Returns true if `habit.json` on disk has been modified externally since
     * we last wrote or imported it. Used by the auto-pull on resume.
     */
    suspend fun hasExternalChanges(): Boolean {
        val prefs = Prefs(context)
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return false
        if (prefs.habitFileRootUri.isBlank()) return false
        val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUri)) ?: return false
        val file = root.findFile(HabitsSyncWorker.FILE_NAME)?.takeIf { it.isFile } ?: return false
        val mtime = file.lastModified().coerceAtLeast(0L)
        return prefs.habitFileRootUri != rootUri || prefs.habitFileLastModified != mtime
    }

    /**
     * Reverse of [scheduleMirror]: read `<root>/habit.json` and load its
     * check-ins + runtime into Room verbatim, so a hand-edited (or synced)
     * file becomes the source of truth. Existing Room rows are wiped first.
     *
     * Check-ins are the source of truth: the derived runtime (cycleStart,
     * grace, lastEvaluatedDate) is recomputed from them via [evaluate] rather
     * than trusted from the file, so a user who hand-edits only `checkIns`
     * still gets a correct streak. Returns false if no Root / file is
     * unavailable.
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
        dao.deleteAllRuntime()
        for (i in 0 until habits.length()) {
            val h = habits.optJSONObject(i) ?: continue
            val id = h.optString("id").takeIf { it.isNotBlank() && it in knownIds } ?: continue
            val checkIns = h.optJSONArray("checkIns") ?: continue
            val rows = (0 until checkIns.length()).mapNotNull { j ->
                val c = checkIns.optJSONObject(j) ?: return@mapNotNull null
                val date = c.optString("date").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                HabitCheckInEntity(
                    habitId = id,
                    date = date,
                    type = c.optString("type", HabitCheckInEntity.TYPE_TAPPED),
                    createdAt = c.optLong("createdAt", System.currentTimeMillis()),
                    note = c.optString("note").takeIf { it.isNotBlank() && !c.isNull("note") },
                )
            }
            if (rows.isNotEmpty()) dao.upsertCheckIns(rows)
        }
        // Recompute runtime from the freshly-imported check-ins so a stale
        // cycleStartDate in the file can't suppress the streak.
        for (id in knownIds) evaluate(id)
        prefs.habitFileRootUri = rootUri
        prefs.habitFileLastModified = file.lastModified().coerceAtLeast(0L)
        return true
    }

    /** Clear derived runtime for habits that no longer exist in the registry. */
    suspend fun pruneOrphans() {
        val knownIds = HabitsRegistry.snapshot().map { it.id }.toSet()
        val orphanRuntime = dao.allRuntime().map { it.habitId } - knownIds
        for (id in orphanRuntime) {
            dao.deleteRuntime(id)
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
     * Clear derived runtime state so the next evaluation recomputes the cycle
     * using the current habit definition without discarding check-in history.
     */
    suspend fun resetRuntime(habitId: String) {
        dao.deleteRuntime(habitId)
        scheduleMirror()
    }

    suspend fun clearHabitRuntime(habitId: String) {
        dao.deleteRuntime(habitId)
        scheduleMirror()
    }

    /**
     * Read-through for the history screen. Runs [evaluate] first so any
     * graced days up to [today] are materialised, then returns every stored
     * check-in for [habitId] ordered by date ascending. The habit definition
     * is returned alongside so the caller can reconstruct the scheduled-day
     * timeline (including missed days, which aren't stored as rows).
     */
    suspend fun history(
        habitId: String,
        today: String = HabitDay.today(),
    ): Pair<HabitDefinition, List<HabitCheckInEntity>>? {
        val habit = HabitsRegistry.byId(habitId) ?: return null
        evaluate(habitId, today)
        return habit to dao.checkIns(habitId)
    }

    /**
     * Snapshot for the home "habits history" mode. For every enabled habit
     * that has started, returns its display state plus one mark per day from
     * the Monday of the current week up to and including [today] (oldest
     * first), so home can paint this week's progress. Days the habit isn't
     * scheduled (or that precede its start) are [HabitDayMark.OFF].
     */
    suspend fun recentForHome(
        today: String = HabitDay.today(),
    ): List<HabitHomeHistory> {
        val monday = HabitDay.addDays(today, -(HabitDay.isoWeekday(today) - 1))
        val span = HabitDay.daysBetween(monday, today)
        return evaluateAll(today)
            .filter { (def, _) -> today >= def.startDate }
            .map { (def, state) ->
                val checkIns = dao.checkIns(def.id).associateBy { it.date }
                val marks = (0..span).map { offset ->
                    val day = HabitDay.addDays(monday, offset)
                    val ci = checkIns[day]
                    when {
                        day < def.startDate || !HabitDay.isScheduled(day, def.daysOfWeek) -> HabitDayMark.OFF
                        ci?.type == HabitCheckInEntity.TYPE_TAPPED -> HabitDayMark.DONE
                        ci?.type == HabitCheckInEntity.TYPE_GRACED -> HabitDayMark.GRACE
                        day == today -> HabitDayMark.TODAY_PENDING
                        else -> HabitDayMark.MISSED
                    }
                }
                HabitHomeHistory(def, state, marks)
            }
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

/** State of one day in the home week dot history. */
enum class HabitDayMark { DONE, GRACE, MISSED, TODAY_PENDING, OFF }

/**
 * One habit's row in the home "habits history" mode: its definition, current
 * display state (for the streak number + tap affordance), and one mark per day
 * for the current week (Monday→today), oldest first.
 */
data class HabitHomeHistory(
    val definition: HabitDefinition,
    val display: HabitDisplayState,
    val recent: List<HabitDayMark>,
)

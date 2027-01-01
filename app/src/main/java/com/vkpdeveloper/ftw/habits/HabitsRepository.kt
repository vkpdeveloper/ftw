package com.vkpdeveloper.ftw.habits

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.storage.FtwRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Glue between the [HabitsRegistry] (definitions in `config.json`) and the
 * Room layer (per-day check-ins). Owns the tap-to-mark-done flow, the
 * done/elapsed tally, and the trigger that mirrors Room into
 * `<root>/habit.json`.
 *
 * Check-ins are the only stored state: there is no cycle, no grace, and no
 * derived runtime row to keep in sync — [HabitProgress] recomputes the two
 * counters from the check-in rows on every read.
 *
 * Storage split (per AGENTS.md rule 7):
 *  - Definitions (name, startDate, enabled, order) → `config.json`
 *  - Per-day events → Room → mirrored to `habit.json`
 */
class HabitsRepository(private val context: Context) {

    private val db = HabitsDatabase.getInstance(context)
    private val dao get() = db.habitsDao()

    /**
     * Current done/elapsed tally for [habitId] as of [today]. Read-only.
     */
    suspend fun evaluate(
        habitId: String,
        today: String = HabitDay.today(),
    ): HabitDisplayState? {
        val habit = HabitsRegistry.byId(habitId) ?: return null
        return HabitProgress.evaluate(habit, dao.checkIns(habitId), today)
    }

    /** Tally every enabled habit. */
    suspend fun evaluateAll(today: String = HabitDay.today()): List<Pair<HabitDefinition, HabitDisplayState>> {
        return HabitsRegistry.enabledOrdered().map { h ->
            h to HabitProgress.evaluate(h, dao.checkIns(h.id), today)
        }
    }

    /**
     * Record today as done for [habitId]. Taps before
     * [HabitDefinition.startDate], on an off-day, or duplicates within the
     * same habit-day are silently ignored.
     *
     * Returns the state after the tap, or null if the habit isn't
     * enabled / doesn't exist.
     */
    suspend fun markToday(
        habitId: String,
        today: String = HabitDay.today(),
        now: Long = System.currentTimeMillis(),
    ): HabitDisplayState? {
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
        // A first-ever tap makes today the real beginning of the habit.
        if (pre.elapsedDays == 0) alignStartDates()
        scheduleMirror()
        return evaluate(habitId, today)
    }

    /**
     * Move each habit's [HabitDefinition.startDate] onto the first day it was
     * actually marked done, and persist that to `config.json`.
     *
     * A habit is created with a startDate the user picks up front, but they
     * may not get around to it for weeks. Left alone, that gap counts as
     * elapsed-but-missed days forever and the tally reads (say) 22/78 for a
     * habit three weeks old. Rewriting the stored date keeps `config.json`
     * honest, so every reader — home, history, the mirror file, the AI
     * tools — agrees on when the habit began without each deriving it.
     *
     * Idempotent and no-op when nothing differs, which is the usual case.
     * Habits with no check-ins are left alone: their startDate is still a
     * plan, not a record. Returns true if anything was rewritten.
     */
    suspend fun alignStartDates(): Boolean {
        val habits = HabitsRegistry.snapshot()
        if (habits.isEmpty()) return false
        var changed = false
        val next = habits.map { habit ->
            val first = HabitProgress.firstDoneDate(dao.checkIns(habit.id)) ?: return@map habit
            if (first == habit.startDate) return@map habit
            changed = true
            habit.copy(startDate = first)
        }
        if (!changed) return false
        return HabitsRegistry.replaceAll(context, next)
    }

    /**
     * Attach a "How did it go?" note to an existing check-in. No-op when the
     * day hasn't been marked (e.g. the user unmarked while the dialog was
     * open) or the note is blank.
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
    suspend fun hasExternalChanges(): Boolean = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val rootUri = FtwRoot.uriString(context)
        if (prefs.habitFileRootUri.isBlank()) return@withContext false
        val root = FtwRoot.dir(context) ?: return@withContext false
        val file = FtwRoot.child(context, root, HabitsSyncWorker.FILE_NAME)?.takeIf { it.isFile } ?: return@withContext false
        val mtime = file.lastModified().coerceAtLeast(0L)
        prefs.habitFileRootUri != rootUri || prefs.habitFileLastModified != mtime
    }

    /**
     * Reverse of [scheduleMirror]: read `<root>/habit.json` and load its
     * check-ins into Room verbatim, so a hand-edited (or synced) file becomes
     * the source of truth. Existing rows for known habits are replaced.
     * Returns false if the file is unavailable.
     */
    suspend fun importFromDisk(): Boolean {
        val prefs = Prefs(context)
        val rootUri = FtwRoot.uriString(context)
        val file = withContext(Dispatchers.IO) {
            val root = FtwRoot.dir(context) ?: return@withContext null
            val file = FtwRoot.child(context, root, HabitsSyncWorker.FILE_NAME)?.takeIf { it.isFile } ?: return@withContext null
            val text = runCatching {
                context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull() ?: return@withContext null
            val habits = runCatching { JSONObject(text).optJSONArray("habits") }.getOrNull() ?: return@withContext null

            val knownIds = HabitsRegistry.snapshot().map { it.id }.toSet()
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
            file
        } ?: return false
        // Imported rows can predate the stored startDate (another device, or a
        // hand-edit) — re-anchor before anyone reads the tally.
        // On the caller's thread, because it calls listeners that update the UI.
        alignStartDates()
        val lastModified = withContext(Dispatchers.IO) { file.lastModified() }
        prefs.habitFileRootUri = rootUri
        prefs.habitFileLastModified = lastModified.coerceAtLeast(0L)
        return true
    }

    /**
     * Pre-load the snapshot for the home day-sentence. Returns the tally for
     * every habit that is enabled, has already started
     * ([HabitDefinition.startDate] in the past or today), and is scheduled for
     * today's weekday ([HabitDefinition.daysOfWeek]). Pair the result with
     * [observeChangeTicks] to know when to recompute.
     */
    suspend fun snapshotForHome(today: String = HabitDay.today()): List<HabitOnHome> {
        val todayWeekday = HabitDay.isoWeekday(today)
        // A profile can pick its own habits for home; Personal shows the ones marked Show on home.
        val chosen = com.vkpdeveloper.ftw.profiles.ProfileStore.homeHabitIds(context)?.mapNotNull { id ->
            HabitsRegistry.byId(id)?.let { h -> h to HabitProgress.evaluate(h, dao.checkIns(h.id), today) }
        }
        return (chosen ?: evaluateAll(today))
            .filter { (def, _) ->
                today >= def.startDate && todayWeekday in def.daysOfWeek
            }
            .map { (def, state) ->
                HabitOnHome(definition = def, display = state)
            }
    }

    /**
     * Every stored check-in for [habitId] ordered by date ascending, for the
     * history screen. The habit definition is returned alongside so the caller
     * can reconstruct the scheduled-day timeline (including missed days, which
     * aren't stored as rows).
     */
    suspend fun history(
        habitId: String,
    ): Pair<HabitDefinition, List<HabitCheckInEntity>>? {
        val habit = HabitsRegistry.byId(habitId) ?: return null
        return habit to dao.checkIns(habitId)
    }

    /**
     * Snapshot for the home "habits history" mode. For every enabled habit
     * that has started, returns its tally plus one mark per day from the
     * Monday of the current week up to and including [today] (oldest first),
     * so home can paint this week's progress. Days the habit isn't scheduled
     * (or that precede its start) are [HabitDayMark.OFF].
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
                        day == today -> HabitDayMark.TODAY_PENDING
                        else -> HabitDayMark.MISSED
                    }
                }
                HabitHomeHistory(def, state, marks)
            }
    }

    /**
     * Every habit, on home or off, with its tally and the last seven days
     * ending today (oldest first), for the Habits list.
     */
    suspend fun overview(today: String = HabitDay.today()): List<HabitOverview> =
        HabitsRegistry.snapshot().map { habit ->
            val checkIns = dao.checkIns(habit.id)
            val tapped = checkIns.filter { it.type == HabitCheckInEntity.TYPE_TAPPED }.map { it.date }.toSet()
            val firstDone = tapped.minOrNull()
            val week = (-6..0).map { habit.statusOn(HabitDay.addDays(today, it), tapped, firstDone, today) }
            HabitOverview(habit, HabitProgress.evaluate(habit, checkIns, today), week)
        }

    /** Add [habit], or replace the one with its id, and re-arm its reminder. */
    suspend fun save(habit: HabitDefinition): Boolean {
        val current = HabitsRegistry.snapshot()
        val next = if (current.any { it.id == habit.id }) {
            current.map { if (it.id == habit.id) habit else it }
        } else {
            current + habit
        }
        val ok = HabitsRegistry.replaceAll(context, next)
        if (ok) runCatching { HabitReminderScheduler.schedule(context, habit) }
        return ok
    }

    /** Remove the habit along with its check-ins, notes and reminder. */
    suspend fun delete(habitId: String): Boolean {
        val next = HabitsRegistry.snapshot().filterNot { it.id == habitId }
        if (!HabitsRegistry.replaceAll(context, next)) return false
        dao.deleteCheckIns(habitId)
        runCatching { HabitReminderScheduler.cancel(context, habitId) }
        scheduleMirror()
        return true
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
enum class HabitDayMark { DONE, MISSED, TODAY_PENDING, OFF }

/**
 * One habit's row in the home "habits history" mode: its definition, current
 * done/elapsed tally, and one mark per day for the current week
 * (Monday→today), oldest first.
 */
data class HabitHomeHistory(
    val definition: HabitDefinition,
    val display: HabitDisplayState,
    val recent: List<HabitDayMark>,
)

/** One habit in the Habits list: tally plus the last seven days, oldest first. */
data class HabitOverview(
    val definition: HabitDefinition,
    val display: HabitDisplayState,
    val lastWeek: List<HabitDayStatus>,
)

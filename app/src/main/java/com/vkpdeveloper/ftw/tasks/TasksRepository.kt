package com.vkpdeveloper.ftw.tasks

import android.content.Context
import com.vkpdeveloper.ftw.profiles.ProfileStore
import com.vkpdeveloper.ftw.profiles.ProfileTasks
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Task lists backed by per-day JSON files ([TasksStore]). Home shows today,
 * plus later days as a fold.
 *
 * Rollover is unconditional for now: any task left undone when the day turns
 * is carried onto today the first time [todayTasks] runs. The old row keeps a
 * `rolledTo` stamp so the historical file still says what happened, and the
 * new row keeps `rolledFrom` pointing at the day it was first written.
 *
 * Callers observe [changes] to know when to re-read; every mutation bumps it
 * and enqueues the SAF mirror.
 */
class TasksRepository(context: Context) {

    private val appContext = context.applicationContext

    /** How far back rollover scans for unfinished work. */
    private val rolloverLookbackDays = 14

    /** Tasks belong to the profile they were typed in; lists show the active one's. */
    private val owner: String? get() = ProfileTasks.owner(appContext)

    suspend fun todayTasks(today: String = TaskDay.today()): List<TaskItem> = withContext(Dispatchers.IO) {
        rollOverInto(today)
        ProfileTasks.owned(TasksStore.read(appContext, today), owner)
    }

    suspend fun tasksOn(date: String): List<TaskItem> = withContext(Dispatchers.IO) {
        ProfileTasks.owned(TasksStore.read(appContext, date), owner)
    }

    /** Other profiles' open tasks for today, by profile id (null is Personal). */
    suspend fun otherProfilesToday(today: String = TaskDay.today()): Map<String?, List<TaskItem>> =
        withContext(Dispatchers.IO) {
            if (!ProfileStore.snapshot(appContext).multiple) return@withContext emptyMap()
            val mine = owner
            TasksStore.read(appContext, today)
                .filter { it.isActive && !it.done && it.profile != mine }
                .groupBy { it.profile }
        }

    /** Moves every task of profile [from] to [to], on every day. Used when a profile is deleted. */
    suspend fun moveProfileTasks(from: String, to: String?) = withContext(Dispatchers.IO) {
        var movedAny = false
        for (date in TasksStore.dates(appContext)) {
            val tasks = TasksStore.read(appContext, date)
            val moved = ProfileTasks.reassign(tasks, from, to)
            if (moved != tasks) {
                TasksStore.write(appContext, date, moved)
                movedAny = true
            }
        }
        if (movedAny) {
            scheduleMirror()
            bump()
        }
    }

    suspend fun add(
        text: String,
        date: String = TaskDay.today(),
        time: String? = null,
    ): TaskItem? = insert(listOf(text to time), date).firstOrNull()

    /** Bulk insert, used by the AI day-planning flow. */
    suspend fun addAll(
        texts: List<String>,
        date: String = TaskDay.today(),
    ): List<TaskItem> = insert(texts.map { it to null }, date)

    /**
     * Every day after [today] that has open tasks, soonest first. Rollover
     * never touches these files, so a day's tasks show up as "today" on the
     * morning they're due.
     */
    suspend fun laterTasks(today: String = TaskDay.today()): List<Pair<String, List<TaskItem>>> =
        withContext(Dispatchers.IO) {
            TasksStore.dates(appContext).filter { it > today }.sorted()
                .map { date -> date to ProfileTasks.owned(TasksStore.read(appContext, date), owner) }
                .filter { (_, tasks) -> tasks.isNotEmpty() }
        }

    private suspend fun insert(
        entries: List<Pair<String, String?>>,
        date: String,
    ): List<TaskItem> = withContext(Dispatchers.IO) {
        val clean = entries.map { (text, time) -> text.trim().take(TaskItem.MAX_TEXT_LENGTH) to time }
            .filter { it.first.isNotEmpty() }
        if (clean.isEmpty()) return@withContext emptyList()

        val existing = TasksStore.read(appContext, date)
        val profile = owner
        // A day holds at most MAX_TASKS_PER_DAY. Overflow is dropped rather
        // than rejected wholesale so a bulk add still lands what it can; the
        // caller compares the returned size against what it asked for.
        val room = MAX_TASKS_PER_DAY - ProfileTasks.owned(existing, profile).size
        if (room <= 0) return@withContext emptyList()

        var nextOrder = (existing.maxOfOrNull { it.order } ?: -1) + 1
        val now = System.currentTimeMillis()
        val added = clean.take(room).map { (text, time) ->
            TaskItem(
                id = UUID.randomUUID().toString(),
                text = text,
                createdAt = now,
                order = nextOrder++,
                time = time,
                profile = profile,
            )
        }
        persist(date, existing + added)
        added
    }

    suspend fun setDone(
        id: String,
        done: Boolean,
        date: String = TaskDay.today(),
    ): Boolean = withContext(Dispatchers.IO) {
        val tasks = TasksStore.read(appContext, date)
        if (tasks.none { it.id == id }) return@withContext false
        persist(date, tasks.map { task ->
            if (task.id != id) task
            else task.copy(done = done, completedAt = if (done) System.currentTimeMillis() else null)
        })
        true
    }

    /** Changes the text, and the time too when [time] is given. */
    suspend fun rename(
        id: String,
        text: String,
        date: String = TaskDay.today(),
        time: String? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val trimmed = text.trim().take(TaskItem.MAX_TEXT_LENGTH)
        if (trimmed.isEmpty()) return@withContext false
        val tasks = TasksStore.read(appContext, date)
        if (tasks.none { it.id == id }) return@withContext false
        persist(date, tasks.map { if (it.id == id) it.copy(text = trimmed, time = time ?: it.time) else it })
        true
    }

    suspend fun delete(id: String, date: String = TaskDay.today()): Boolean = withContext(Dispatchers.IO) {
        val tasks = TasksStore.read(appContext, date)
        if (tasks.none { it.id == id }) return@withContext false
        persist(date, tasks.filterNot { it.id == id })
        true
    }

    /**
     * Put back a task removed from [date] (Undo after delete or move), at the
     * position it held. Rows from its old slot onwards shift down one.
     */
    suspend fun restore(task: TaskItem, date: String = TaskDay.today()): Boolean = withContext(Dispatchers.IO) {
        val tasks = TasksStore.read(appContext, date)
        if (tasks.any { it.id == task.id }) return@withContext false
        if (ProfileTasks.owned(tasks, task.profile).size >= MAX_TASKS_PER_DAY) return@withContext false
        val shifted = tasks.map { if (it.order >= task.order) it.copy(order = it.order + 1) else it }
        persist(date, shifted + task)
        true
    }

    /** Replace today's list wholesale, preserving ids where the text matches. */
    suspend fun replaceAll(
        texts: List<String>,
        date: String = TaskDay.today(),
    ): List<TaskItem> = withContext(Dispatchers.IO) {
        val profile = owner
        val previous = ProfileTasks.owned(TasksStore.read(appContext, date), profile)
        val byText = previous.associateBy { it.text }
        val now = System.currentTimeMillis()
        val replaced = texts.map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(MAX_TASKS_PER_DAY)
            .mapIndexed { index, text ->
                val capped = text.take(TaskItem.MAX_TEXT_LENGTH)
                byText[capped]?.copy(order = index)
                    ?: TaskItem(
                        id = UUID.randomUUID().toString(),
                        text = capped,
                        createdAt = now,
                        order = index,
                        profile = profile,
                    )
            }
        val history = TasksStore.read(appContext, date).filterNot { it.isActive && it.profile == profile }
        persist(date, history + replaced)
        replaced
    }

    /**
     * Carry unfinished tasks from earlier days onto [today]. Idempotent: a row
     * is only moved once because moving it stamps `rolledTo`.
     */
    private fun rollOverInto(today: String) {
        val oldest = TaskDay.addDays(today, -rolloverLookbackDays)
        val earlier = TasksStore.dates(appContext).filter { it >= oldest && it < today }.sorted()
        if (earlier.isEmpty()) return
        // With nothing open in the earlier files, today's own file can't change the
        // outcome. With something open it can, by making room for what didn't fit.
        // Led by the day, or today's file would pass for an earlier one tomorrow.
        val earlierFiles = listOf(today) + earlier.map(::stamp)
        val allFiles = earlierFiles + stamp(today)
        val last = lastRollover
        if (last == earlierFiles || last == allFiles) return
        val foundOpen = rollOver(today, earlier)
        // Taken before the pass: a move rewrites the files, which only costs one more empty pass.
        lastRollover = if (foundOpen) allFiles else earlierFiles
    }

    private fun stamp(date: String): String =
        TasksStore.file(appContext, date).let { "$date:${it.lastModified()}:${it.length()}" }

    /** Returns whether any earlier day had an open task, moved or not. */
    private fun rollOver(today: String, earlier: List<String>): Boolean {
        val todayTasks = TasksStore.read(appContext, today).toMutableList()
        var nextOrder = (todayTasks.maxOfOrNull { it.order } ?: -1) + 1
        var foundOpen = false
        var movedAny = false

        for (date in earlier) {
            val dayTasks = TasksStore.read(appContext, date)
            val open = dayTasks.filter { it.isActive && !it.done }
            if (open.isEmpty()) continue
            foundOpen = true
            // Respect the per-day ceiling. What doesn't fit is left untouched on
            // its original day — no rolledTo stamp — so it is still pending and
            // gets carried forward again once today has room. Dropping it to
            // honour the cap would lose work the user never finished.
            val pending = ProfileTasks.fitting(open, todayTasks, MAX_TASKS_PER_DAY)
            if (pending.isEmpty()) continue

            val pendingIds = pending.mapTo(mutableSetOf()) { it.id }
            TasksStore.write(
                appContext,
                date,
                dayTasks.map { if (it.id in pendingIds) it.copy(rolledTo = today) else it },
            )
            pending.forEach { task ->
                todayTasks += task.copy(
                    id = UUID.randomUUID().toString(),
                    order = nextOrder++,
                    rolledFrom = task.rolledFrom ?: date,
                    rolledTo = null,
                    // A time on a day that has passed means nothing on the next.
                    time = null,
                )
            }
            movedAny = true
        }

        if (movedAny) {
            TasksStore.write(appContext, today, todayTasks)
            scheduleMirror()
            bump()
        }
        return foundOpen
    }

    private fun persist(date: String, tasks: List<TaskItem>) {
        val normalized = tasks.sortedBy { it.order }.mapIndexed { index, task -> task.copy(order = index) }
        TasksStore.write(appContext, date, normalized)
        scheduleMirror()
        bump()
    }

    private fun scheduleMirror() {
        val request = OneTimeWorkRequestBuilder<TasksSyncWorker>().build()
        WorkManager.getInstance(appContext)
            .enqueueUniqueWork(TasksSyncWorker.WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    private fun bump() {
        mutableChanges.value = System.currentTimeMillis()
    }

    companion object {
        /**
         * Hard ceiling on active tasks per day. Eight is what fits on the home
         * screen without the list turning into a backlog you scroll past — the
         * point of the feature is a day you can actually finish.
         */
        const val MAX_TASKS_PER_DAY = 8

        private val mutableChanges = MutableStateFlow(0L)

        /**
         * The day of the last rollover pass and the files its outcome depends on,
         * with their sizes and times. Today's file is among them only when the
         * pass found open tasks.
         */
        @Volatile
        private var lastRollover: List<String>? = null

        /** Emits on every task mutation, app-wide. */
        val changes: StateFlow<Long> = mutableChanges

        /** Nudge observers after an out-of-band edit (e.g. a SAF import). */
        fun notifyChanged() {
            mutableChanges.value = System.currentTimeMillis()
        }
    }
}

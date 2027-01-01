package com.vkpdeveloper.ftw.link

import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import com.vkpdeveloper.ftw.finance.SmsTransactionParser
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.habits.HabitDay
import com.vkpdeveloper.ftw.habits.HabitDefinition
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.usageStats.EventLogWrapper
import com.vkpdeveloper.ftw.profiles.ProfileStore
import com.vkpdeveloper.ftw.storage.FtwRoot
import com.vkpdeveloper.ftw.tasks.TaskDay
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TasksRepository
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * `calm`: deep mode, profiles, the phone's lists and screen time. The phone
 * stays the only place these live; computers read them and make the same
 * changes the phone's own screens make.
 *
 * Sync item shapes:
 * - tasks: [TaskItem.toJson] plus `date` (the task day it lives on).
 * - habits: [HabitDefinition.toJson] plus `doneToday`, `canTapToday`, `doneDays`, `elapsedDays`.
 *   Upsert with a known `id` sets `doneToday` and/or `name`; without one it adds a habit by `name`.
 * - spends: `{id, amount, currency, category, merchant, remark, day, time}`, the last 30 days.
 *   Upsert adds a typed-in spend from `amount`, `note?`, `category?`. Saved spends are not edited.
 * - notes: `{id, text, updated, rev?}`, `id` is the file name in the notes folder. Listed with
 *   `known` (`{id: rev}` the computer already has), a note whose `rev` matches comes without `text`.
 */
object LinkCalm {
    private val deepLengths = setOf(25, 50, 90)

    fun deepState(context: Context): JSONObject {
        val active = DeepModeManager.isActive(context)
        return JSONObject()
            .put("t", "deep.state")
            .put("active", active)
            .apply {
                if (active) {
                    Prefs(context).deepModeGoal.takeIf { it.isNotBlank() }?.let { put("goal", it) }
                    DeepModeManager.endsAt(context)?.let { put("endsAt", it) }
                    Prefs(context).deepModeStartedAt.takeIf { it > 0L }?.let { put("startedAt", it) }
                }
            }
    }

    fun deepStart(context: Context, goal: String, minutes: Int) {
        if (minutes !in deepLengths) throw LinkError.failed("Pick 25, 50 or 90 minutes")
        if (DeepModeManager.isActive(context)) throw LinkError.busy("Deep mode is already on")
        // enable() would open settings to ask for access, which a computer can't tap through.
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) throw LinkError.denied("Turn on Do Not Disturb access for CalmOS")
        if (!DeepModeManager.enable(context, goal, minutes)) throw LinkError.failed("Could not start deep mode")
    }

    /** The phone's own assistant can't end deep mode; the person at the computer can, like home's end card. */
    fun deepEnd(context: Context) {
        DeepModeManager.endNow(context) ?: throw LinkError.notFound("Deep mode is off")
    }

    fun profileState(context: Context): JSONObject {
        val snapshot = ProfileStore.snapshot(context)
        val profiles = JSONArray()
        snapshot.profiles.forEach { profiles.put(JSONObject().put("id", it.id).put("name", it.name)) }
        return JSONObject()
            .put("t", "profile.state")
            .put("id", snapshot.activeId)
            .put("name", snapshot.active.name)
            .put("profiles", profiles)
    }

    fun profileSet(context: Context, id: String) {
        ProfileStore.find(context, id) ?: throw LinkError.notFound("That profile is gone")
        if (ProfileStore.activeId(context) == id) return
        if (!ProfileStore.switchTo(context, id, auto = false)) throw LinkError.failed("Could not switch")
    }

    /** [known] is what the computer already has, for notes: `{id: rev}`. */
    suspend fun list(context: Context, kind: String, known: JSONObject? = null): JSONArray = when (kind) {
        "tasks" -> tasks(context)
        "habits" -> habits(context)
        "spends" -> spends(context)
        "notes" -> notes(context, known)
        else -> throw LinkError.unsupported()
    }

    suspend fun upsert(context: Context, kind: String, item: JSONObject): JSONObject = when (kind) {
        "tasks" -> upsertTask(context, item)
        "habits" -> upsertHabit(context, item)
        "spends" -> addSpend(context, item)
        "notes" -> upsertNote(context, item)
        else -> throw LinkError.unsupported()
    }

    /** [date] is the task day, for tasks. */
    suspend fun delete(context: Context, kind: String, id: String, date: String) {
        when (kind) {
            "tasks" -> {
                val day = date.takeIf(TaskDay::isValid) ?: TaskDay.today()
                if (!TasksRepository(context).delete(id, day)) throw LinkError.notFound()
                TasksRepository.notifyChanged()
            }
            "habits" -> if (!HabitsRepository(context).delete(id)) throw LinkError.notFound()
            "notes" -> noteFile(context, id)?.delete() ?: throw LinkError.notFound()
            "spends" -> throw LinkError.unsupported("Delete saved spends on the phone")
            else -> throw LinkError.unsupported()
        }
    }

    // Tasks

    private suspend fun tasks(context: Context): JSONArray {
        val repo = TasksRepository(context)
        val today = TaskDay.today()
        val items = JSONArray()
        repo.todayTasks(today).forEach { items.put(it.toJson().put("date", today)) }
        repo.laterTasks(today).forEach { (date, tasks) -> tasks.forEach { items.put(it.toJson().put("date", date)) } }
        return items
    }

    private suspend fun upsertTask(context: Context, item: JSONObject): JSONObject {
        val repo = TasksRepository(context)
        val date = item.optString("date").takeIf(TaskDay::isValid) ?: TaskDay.today()
        val text = item.optString("text").trim()
        val time = item.optString("time").takeIf { it.matches(Regex("\\d{2}:\\d{2}")) }
        val id = item.optString("id").takeIf { it.isNotBlank() }
        val saved: TaskItem = if (id == null) {
            if (text.isEmpty()) throw LinkError.failed("A task needs words")
            repo.add(text, date, time) ?: throw LinkError.busy("That day is full")
        } else {
            val current = repo.tasksOn(date).firstOrNull { it.id == id } ?: throw LinkError.notFound("That task is gone")
            if (text.isNotEmpty() && (text != current.text || time != null)) repo.rename(id, text, date, time)
            if (item.has("done") && item.optBoolean("done") != current.done) repo.setDone(id, item.optBoolean("done"), date)
            repo.tasksOn(date).first { it.id == id }
        }
        TasksRepository.notifyChanged()
        return saved.toJson().put("date", date)
    }

    // Habits

    private suspend fun habits(context: Context): JSONArray {
        loadHabits(context)
        val items = JSONArray()
        HabitsRepository(context).evaluateAll().forEach { (habit, state) -> items.put(habitJson(habit, state)) }
        return items
    }

    /**
     * Loads habits once and waits for it. Not warmUp: that reloads on every
     * call and tells every listener, which would send sync.changed back to
     * the computer that just listed them, which lists again.
     */
    private suspend fun loadHabits(context: Context) {
        if (!HabitsRegistry.loaded) HabitsRegistry.reload(context)
    }

    private fun habitJson(habit: HabitDefinition, state: com.vkpdeveloper.ftw.habits.HabitDisplayState?) =
        habit.toJson().apply {
            put("doneToday", state?.isDoneToday == true)
            put("canTapToday", state?.canTapToday == true)
            put("doneDays", state?.doneDays ?: 0)
            put("elapsedDays", state?.elapsedDays ?: 0)
        }

    private suspend fun upsertHabit(context: Context, item: JSONObject): JSONObject {
        loadHabits(context)
        val repo = HabitsRepository(context)
        val name = item.optString("name").trim().take(60)
        val known = item.optString("id").takeIf { it.isNotBlank() }?.let(HabitsRegistry::byId)
        val habit = when {
            known != null -> {
                if (name.isNotEmpty() && name != known.name) {
                    val renamed = known.copy(name = name)
                    if (!repo.save(renamed)) throw LinkError.failed("Could not save")
                    renamed
                } else known
            }
            item.has("id") && item.optString("id").isNotBlank() -> throw LinkError.notFound("That habit is gone")
            name.isEmpty() -> throw LinkError.failed("A habit needs a name")
            else -> {
                if (HabitsRegistry.enabledOrdered().size >= HabitDefinition.MAX_ENABLED) {
                    throw LinkError.busy("You have ${HabitDefinition.MAX_ENABLED} habits already")
                }
                val added = HabitDefinition(
                    name = name,
                    startDate = HabitDay.today(),
                    order = (HabitsRegistry.snapshot().maxOfOrNull { it.order } ?: -1) + 1,
                )
                if (!repo.save(added)) throw LinkError.failed("Could not save")
                added
            }
        }
        if (item.has("doneToday")) {
            if (item.optBoolean("doneToday")) repo.markToday(habit.id) else repo.unmarkToday(habit.id)
        }
        return habitJson(habit, repo.evaluate(habit.id))
    }

    // Spends

    private val isoDay = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    private suspend fun spends(context: Context): JSONArray {
        val end = Calendar.getInstance()
        val start = (end.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -30) }
        val rows = SpentsDatabase.getInstance(context).spentsDao()
            .observeRangeRecent(isoDay.format(start.time), isoDay.format(end.time), 200)
            .first()
        val items = JSONArray()
        // A day-end check with nothing spent is saved as 0; it isn't a spend.
        rows.filter { it.amount > 0 }.forEach { row ->
            items.put(
                JSONObject()
                    .put("id", row.id)
                    .put("amount", row.amount)
                    .put("currency", row.currency)
                    .put("category", row.category)
                    .put("merchant", row.merchant)
                    .put("remark", row.remark)
                    .put("day", row.day)
                    .put("time", row.smsReceivedAt),
            )
        }
        return items
    }

    /** Like typing "spent 250 food" in the drawer, but saved straight away since nobody is at the phone. */
    private fun addSpend(context: Context, item: JSONObject): JSONObject {
        val amount = item.optDouble("amount").takeIf { it > 0 && it < 100_000_000 }
            ?: throw LinkError.failed("Say an amount above zero")
        val note = item.optString("note").trim().take(80)
        val repo = MoneyLogRepository(context)
        if (repo.ensureFinanceDirectory().isFailure) throw LinkError.unsupported("Set up spending on the phone first")
        val pending = SmsTransactionParser.parseManualSpend("spent $amount $note".trim(), System.currentTimeMillis())
            ?: throw LinkError.failed("Say an amount above zero")
        val category = item.optString("category").trim().ifEmpty { "Other" }
        repo.finalizePending(pending, amount, category, pending.accountId, note)
            .onFailure { throw LinkError.failed(it.message ?: "Could not save the spend") }
        return JSONObject()
            .put("id", pending.id)
            .put("amount", amount)
            .put("currency", pending.currency)
            .put("category", category)
            .put("merchant", pending.merchant)
            .put("remark", note)
            .put("day", isoDay.format(Date(pending.smsReceivedAt)))
            .put("time", pending.smsReceivedAt)
    }

    // Notes

    private const val NOTES_DIR = "notes"
    private val noteName = Regex("[\\w .-]{1,120}\\.md")

    private fun notesDir(context: Context) =
        FtwRoot.subDirectory(context, NOTES_DIR) ?: throw LinkError.unsupported("Set the storage folder on the phone first")

    private fun noteFile(context: Context, id: String) =
        if (noteName.matches(id)) FtwRoot.child(context, notesDir(context), id) else null

    private class NoteFile(val name: String, val uri: Uri, val updated: Long, val size: Long)

    private fun notes(context: Context, known: JSONObject?): JSONArray {
        val dir = notesDir(context)
        val files = runCatching { listNotes(context, dir) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: listNotesSlowly(dir)
        val now = System.currentTimeMillis()
        val items = JSONArray()
        files.sortedByDescending { it.updated }.take(200).forEach { file ->
            val item = JSONObject().put("id", file.name).put("updated", file.updated)
            val rev = noteRev(file.updated, file.size, now)
            if (rev != null) item.put("rev", rev)
            if (rev == null || known?.optString(file.name) != rev) {
                val text = context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                item.put("text", text.trimEnd())
            }
            items.put(item)
        }
        return items
    }

    /** All of the notes folder in one query, where DocumentFile asks once per file and property. Null when it can't. */
    private fun listNotes(context: Context, dir: DocumentFile): List<NoteFile>? {
        if (dir.uri.scheme == "file") {
            val path = dir.uri.path ?: return null
            return File(path).listFiles()?.filter { it.isFile && it.name.endsWith(".md") }
                ?.map { NoteFile(it.name, Uri.fromFile(it), it.lastModified(), it.length()) }
        }
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(dir.uri, DocumentsContract.getDocumentId(dir.uri))
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        return context.contentResolver.query(children, columns, null, null, null)?.use { cursor ->
            val found = ArrayList<NoteFile>(cursor.count.coerceAtLeast(0))
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                val mime = cursor.getString(2)
                if (mime.isNullOrEmpty() || mime == DocumentsContract.Document.MIME_TYPE_DIR || !name.endsWith(".md")) continue
                val updated = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                val size = if (cursor.isNull(4)) -1L else cursor.getLong(4)
                found += NoteFile(name, DocumentsContract.buildDocumentUriUsingTree(dir.uri, id), updated, size)
            }
            found
        }
    }

    private fun listNotesSlowly(dir: DocumentFile): List<NoteFile> =
        dir.listFiles()
            .filter { it.isFile && it.name?.endsWith(".md") == true }
            .map { NoteFile(it.name.orEmpty(), it.uri, it.lastModified(), it.length()) }

    private fun upsertNote(context: Context, item: JSONObject): JSONObject {
        val text = item.optString("text").trimEnd()
        if (text.isBlank()) throw LinkError.failed("A note needs words")
        val dir = notesDir(context)
        val id = item.optString("id").takeIf { it.isNotBlank() }
        val file = if (id != null) {
            noteFile(context, id) ?: throw LinkError.notFound("That note is gone")
        } else {
            val name = SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US).format(Date()) + ".md"
            FtwRoot.createFile(context, dir, "text/markdown", name) ?: throw LinkError.failed("Could not save the note")
        }
        context.contentResolver.openOutputStream(file.uri, "wt")?.use { it.write("$text\n".toByteArray()) }
            ?: throw LinkError.failed("Could not save the note")
        return JSONObject().put("id", file.name).put("text", text).put("updated", System.currentTimeMillis())
    }

    // Screen time

    fun screenTime(context: Context, days: Int): JSONObject {
        if (!LinkFeatures.screenTime(context)) throw LinkError.denied("Screen time is off in Settings > Computers")
        val count = days.coerceIn(1, 7)
        val usage = EventLogWrapper(context)
        val result = JSONArray()
        for (offset in 0 until count) {
            val date = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -offset) }
            val minutes = HashMap<String, Long>()
            usage.getForegroundStatsByRelativeDay(offset).forEach { stat ->
                if (stat.packageName == context.packageName) return@forEach
                minutes[stat.packageName] = (minutes[stat.packageName] ?: 0L) + (stat.endTime - stat.beginTime)
            }
            val apps = JSONArray()
            minutes.entries
                .map { it.key to it.value / 60_000L }
                .filter { it.second > 0 }
                .sortedByDescending { it.second }
                .forEach { (pkg, mins) ->
                    apps.put(JSONObject().put("pkg", pkg).put("label", LinkNotifications.label(context, pkg)).put("minutes", mins))
                }
            result.put(JSONObject().put("date", isoDay.format(date.time)).put("apps", apps))
        }
        return JSONObject().put("days", result)
    }
}

/**
 * A note's version for `known`: when it was last changed and its size. Null,
 * so its words are always sent, when the folder doesn't say, and for a few
 * seconds after a change, since some folders keep times only to the second
 * and a second edit within it could look the same.
 */
internal fun noteRev(updated: Long, size: Long, now: Long): String? =
    if (updated > 0 && size >= 0 && now - updated >= 3_000) "$updated:$size" else null

package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppConfigStore
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository
import com.vkpdeveloper.ftw.chatgpt.tools.RecordTools
import com.vkpdeveloper.ftw.tasks.TaskDay
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** How to put one AI change back: a [kind] registered with [AiReceipts.registerUndo] and its arguments. */
data class AiUndo(val kind: String, val args: JSONObject = JSONObject())

/** A saved receipt. [canUndo] is true while Undo is still possible. */
data class AiReceipt(val id: Long, val text: String, val canUndo: Boolean)

/**
 * Receipts and Undo for everything AI changes (N17, A09).
 *
 * A REVERSIBLE action (see [AiRisk]) calls [add] with a plain sentence of what
 * changed ("Added “Buy milk” to tasks.") and the inverse operation. The
 * receipt is saved (Settings > AI > Activity lists it with Undo) and, with
 * [toast], shown as an FtwToast with Undo.
 *
 * Inverse operations are stored as JSON so Undo works after the screen that
 * made the change is gone. A feature adds its own kind with [registerUndo].
 */
object AiReceipts {
    /** Undo stays possible for a day; after that the world has usually moved on. */
    private const val UNDO_WINDOW_MS = AiLog.DAY_MS

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handlers = ConcurrentHashMap<String, suspend (Context, JSONObject) -> Boolean>()

    init {
        registerBuiltIns()
    }

    /** [handler] returns false when the change can no longer be put back. */
    fun registerUndo(kind: String, handler: suspend (Context, JSONObject) -> Boolean) {
        handlers[kind] = handler
    }

    suspend fun add(
        context: Context,
        surface: AiSurface,
        text: String,
        undo: AiUndo? = null,
        toast: Boolean = false,
    ): AiReceipt {
        val id = withContext(Dispatchers.IO) {
            AiDatabase.get(context).dao().insertReceipt(
                AiReceiptEntry(
                    at = System.currentTimeMillis(),
                    surface = surface.name,
                    text = text,
                    undoKind = undo?.kind,
                    undoArgs = undo?.args?.toString(),
                ),
            )
        }
        val receipt = AiReceipt(id, text, undo != null)
        if (toast) toast(context, receipt)
        return receipt
    }

    /** Shows [receipt] as a toast, with Undo when it has one. */
    fun toast(context: Context, receipt: AiReceipt) {
        val app = context.applicationContext
        FtwToast.show(
            app,
            ToastMessage(
                text = receipt.text,
                action = if (receipt.canUndo) "Undo" else null,
                onAction = { scope.launch { undoAndSay(app, receipt.id) } },
            ),
        )
    }

    /** Undo and tell the person what happened. */
    suspend fun undoAndSay(context: Context, id: Long): Boolean {
        val done = undo(context, id)
        FtwToast.show(context, ToastMessage(if (done) "Undone" else "Can't undo that now"))
        return done
    }

    suspend fun undo(context: Context, id: Long): Boolean = withContext(Dispatchers.IO) {
        val dao = AiDatabase.get(context).dao()
        val entry = dao.receipt(id) ?: return@withContext false
        if (!canUndo(entry)) return@withContext false
        val handler = handlers[entry.undoKind] ?: return@withContext false
        val args = runCatching { JSONObject(entry.undoArgs.orEmpty()) }.getOrDefault(JSONObject())
        val done = runCatching { handler(context.applicationContext, args) }.getOrDefault(false)
        if (done) dao.markUndone(id)
        done
    }

    fun canUndo(entry: AiReceiptEntry, now: Long = System.currentTimeMillis()): Boolean =
        !entry.undone && entry.undoKind != null && now - entry.at < UNDO_WINDOW_MS

    suspend fun list(context: Context): List<AiReceiptEntry> = withContext(Dispatchers.IO) {
        AiDatabase.get(context).dao().receiptsSince(System.currentTimeMillis() - AiSettings(context).activityDays * AiLog.DAY_MS)
    }

    /**
     * The receipt for a successful tool call, or null when the tool changes
     * nothing. [data] is the tool's `data` object.
     */
    fun forTool(name: String, args: JSONObject, data: JSONObject): Pair<String, AiUndo?>? = when (name) {
        "add_tasks" -> {
            val tasks = data.optJSONArray("tasks") ?: JSONArray()
            val texts = List(tasks.length()) { tasks.optJSONObject(it)?.optString("text").orEmpty() }.filter { it.isNotBlank() }
            val ids = JSONArray(List(tasks.length()) { tasks.optJSONObject(it)?.optString("id").orEmpty() }.filter { it.isNotBlank() })
            val day = data.optString("date").takeIf { it.isNotBlank() && it != TaskDay.today() }
            val where = if (day == null) "" else " for $day"
            val text = when (texts.size) {
                0 -> "Added tasks$where."
                1 -> "Added “${texts[0]}” to tasks$where."
                else -> "Added ${texts.size} tasks$where: " + quotedList(texts) + "."
            }
            text to AiUndo("delete_tasks", JSONObject().put("date", data.optString("date")).put("ids", ids))
        }
        "update_task" -> {
            val label = data.optString("text").ifBlank { "the task" }.let { if (it == "the task") it else "“$it”" }
            val base = JSONObject().put("id", data.optString("task_id")).put("date", data.optString("date"))
            when (data.optString("action")) {
                "complete" -> "Marked $label done." to AiUndo("task_done", base.put("done", false))
                "reopen" -> "Reopened $label." to AiUndo("task_done", base.put("done", true))
                "rename" -> "Renamed to “${args.optString("text")}”." to
                    data.optString("previous_text").takeIf { it.isNotBlank() }?.let { AiUndo("task_rename", base.put("text", it)) }
                "delete" -> "Deleted $label." to null
                else -> null
            }
        }
        "mark_habit" -> {
            val habit = data.optString("habit_name").ifBlank { "Habit" }
            val marked = data.optString("action") == "mark"
            val undo = if (marked && data.optBoolean("already_done")) null
            else AiUndo("habit", JSONObject().put("habit_id", args.optString("habit_id")).put("action", if (marked) "unmark" else "mark"))
            (if (marked) "$habit marked done for today." else "$habit unmarked for today.") to undo
        }
        "remember_memory" -> "Saved to memory: ${data.optString("answer")}" to
            if (data.optString("event") == "created") AiUndo("forget_memory", JSONObject().put("key", data.optString("key"))) else null
        "forget_memory" -> {
            val previous = data.optJSONObject("previous")
            "Forgot ${data.optString("key").replace('_', ' ')}." to previous?.let { AiUndo("remember_memory", it) }
        }
        "append_log" -> data.optJSONObject("undo").let { undo ->
            "Logged ${data.optString("preview").ifBlank { data.optString("kind") }}." to undo?.let { AiUndo("log_entry", it) }
        }
        "propose_config_change" -> {
            val lines = data.optJSONArray("changed")?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty()
            "${AiSettingsChanges.title(lines).replace("Change", "Changed")}: ${lines.joinToString("; ")}" to data.optJSONArray("undo")?.let { AiUndo("restore_settings", JSONObject().put("changes", it)) }
        }
        else -> com.vkpdeveloper.ftw.actions.ActionCatalog.receiptFor(name, data)
    }

    private fun quotedList(items: List<String>): String {
        val quoted = items.map { "“$it”" }
        return if (quoted.size == 2) "${quoted[0]} and ${quoted[1]}" else quoted.dropLast(1).joinToString(", ") + " and " + quoted.last()
    }

    private fun registerBuiltIns() {
        registerUndo(AiSetup.UNDO_KIND, AiSetup::undo)
        registerUndo("delete_tasks") { context, args ->
            val date = args.optString("date").ifBlank { TaskDay.today() }
            val ids = args.optJSONArray("ids") ?: JSONArray()
            val repo = TasksRepository(context)
            var any = false
            for (i in 0 until ids.length()) any = repo.delete(ids.optString(i), date) || any
            if (any) TasksRepository.notifyChanged()
            any
        }
        registerUndo("task_done") { context, args ->
            TasksRepository(context).setDone(args.optString("id"), args.optBoolean("done"), args.optString("date").ifBlank { TaskDay.today() })
                .also { if (it) TasksRepository.notifyChanged() }
        }
        registerUndo("task_rename") { context, args ->
            TasksRepository(context).rename(args.optString("id"), args.optString("text"), args.optString("date").ifBlank { TaskDay.today() })
                .also { if (it) TasksRepository.notifyChanged() }
        }
        registerUndo("habit") { context, args ->
            RecordTools(context).markHabit(
                JSONObject().put("habit_id", args.optString("habit_id")).put("action", args.optString("action")).put("note", JSONObject.NULL),
            ).optBoolean("written")
        }
        registerUndo(com.vkpdeveloper.ftw.actions.ActionCatalog.UNDO_REMINDER, com.vkpdeveloper.ftw.actions.ReminderTools::undo)
        registerUndo(com.vkpdeveloper.ftw.actions.ActionCatalog.UNDO_SCHEDULED, com.vkpdeveloper.ftw.actions.ScheduledAsks::undo)
        registerUndo(com.vkpdeveloper.ftw.actions.ActionCatalog.UNDO_ERRAND, com.vkpdeveloper.ftw.actions.Errands::undo)
        registerUndo("log_entry") { context, args ->
            com.vkpdeveloper.ftw.logs.QuickLogRepository(context).remove(args.optString("kind"), args.optLong("at_ms")).getOrDefault(false)
        }
        registerUndo("forget_memory") { context, args -> MemoryRepository(context).forget(args.optString("key")) }
        registerUndo("remember_memory") { context, args ->
            MemoryRepository(context).remember(args.optString("key"), args.optString("question"), args.optString("answer"))
            true
        }
        registerUndo("restore_settings") { context, args ->
            val plan = runCatching {
                AiSettingsChanges.plan(AppConfigStore.live(context), args.optJSONArray("changes") ?: JSONArray())
            }.getOrNull() ?: return@registerUndo false
            AppConfigStore.applyLive(context, AppConfig.fromJson(plan.next))
            true
        }
        registerUndo("flashlight") { context, args ->
            withContext(Dispatchers.Main) {
                val manager = context.getSystemService(CameraManager::class.java)
                val camera = manager.cameraIdList.firstOrNull {
                    manager.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: return@withContext false
                manager.setTorchMode(camera, args.optBoolean("enabled"))
                true
            }
        }
    }
}

package com.vkpdeveloper.ftw.tasks

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local, always-available store for per-day task files.
 *
 * Canonical location is app-internal `filesDir/tasks/YYYY-MM-DD.json`, so the
 * home screen keeps working before the user has picked an FTW Root. Every
 * write also enqueues [TasksSyncWorker], which mirrors the same files into
 * `<root>/tasks/` when a root exists.
 *
 * File shape:
 * ```
 * {
 *   "version": 1,
 *   "date": "2026-07-25",
 *   "updatedAt": 1753…,
 *   "tasks": [
 *     { "id": "…", "text": "ship tasks", "done": false, "createdAt": 1753…,
 *       "completedAt": null, "order": 0, "rolledFrom": null, "rolledTo": null }
 *   ]
 * }
 * ```
 */
object TasksStore {

    const val DIR_NAME = "tasks"
    private const val VERSION = 1

    fun dir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    fun file(context: Context, date: String): File = File(dir(context), "$date.json")

    /** Every stored date, newest first. */
    fun dates(context: Context): List<String> =
        dir(context).listFiles()
            ?.mapNotNull { it.name.removeSuffix(".json").takeIf { d -> it.name.endsWith(".json") && TaskDay.isValid(d) } }
            ?.sortedDescending()
            .orEmpty()

    fun read(context: Context, date: String): List<TaskItem> {
        val file = file(context, date)
        if (!file.exists()) return emptyList()
        val text = runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return emptyList()
        return parse(text)
    }

    fun parse(text: String): List<TaskItem> {
        val array = runCatching { JSONObject(text).optJSONArray("tasks") }.getOrNull() ?: return emptyList()
        return (0 until array.length())
            .mapNotNull { i -> array.optJSONObject(i)?.let(TaskItem::fromJson) }
            .sortedBy { it.order }
    }

    fun write(context: Context, date: String, tasks: List<TaskItem>) {
        val payload = JSONObject()
            .put("version", VERSION)
            .put("date", date)
            .put("updatedAt", System.currentTimeMillis())
            .put("tasks", JSONArray().apply {
                tasks.sortedBy { it.order }.forEach { put(it.toJson()) }
            })
        runCatching { file(context, date).writeText(payload.toString(2)) }
    }
}

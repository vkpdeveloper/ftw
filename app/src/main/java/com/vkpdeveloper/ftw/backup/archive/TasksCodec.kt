package com.vkpdeveloper.ftw.backup.archive

import android.content.Context
import com.vkpdeveloper.ftw.tasks.TasksStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Per-day task files from `filesDir/tasks/`.
 *
 * These are authoritative: the copy under the FTW Root is a bounded 60-day
 * one-way mirror, so an old day exists only here.
 *
 * The day files are carried as raw text rather than parsed into [TasksStore]'s
 * model and re-serialised. That keeps fields this build doesn't know about
 * (added by a future version, or removed from `TaskItem`) intact through a
 * round-trip, and avoids rewriting `updatedAt` on every backup — which would
 * defeat the content-hash short-circuit that lets an unchanged day skip its
 * upload.
 */
object TasksCodec {

    const val FILE_NAME = "tasks/tasks.json"
    private const val VERSION = 1

    data class Export(val text: String, val dayCount: Int, val taskCount: Int)

    fun export(context: Context): Export {
        val days = JSONArray()
        var taskCount = 0
        TasksStore.dates(context).sorted().forEach { date ->
            val file = TasksStore.file(context, date)
            val text = runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: return@forEach
            taskCount += TasksStore.parse(text).size
            days.put(JSONObject().put("date", date).put("payload", text))
        }
        val json = JSONObject()
            .put("version", VERSION)
            .put("days", days)
            .toString(2)
        return Export(text = json, dayCount = days.length(), taskCount = taskCount)
    }

    /**
     * Write each day file back verbatim. Days present on this device but absent
     * from the archive are left alone — restoring must not delete work done
     * since the backup was taken.
     */
    fun import(context: Context, text: String) {
        val json = JSONObject(text)
        if (json.optInt("version", 0) > VERSION) {
            throw IncompatibleBackupException(
                "This backup's tasks were written by a newer version of CalmOS.",
            )
        }
        val days = json.optJSONArray("days") ?: return
        // Touching dir() first creates filesDir/tasks when this is a fresh install.
        TasksStore.dir(context)
        for (index in 0 until days.length()) {
            val day = days.optJSONObject(index) ?: continue
            val date = day.optString("date").takeIf(String::isNotBlank) ?: continue
            val payload = day.optString("payload").takeIf(String::isNotBlank) ?: continue
            runCatching { TasksStore.file(context, date).writeText(payload) }
        }
    }
}

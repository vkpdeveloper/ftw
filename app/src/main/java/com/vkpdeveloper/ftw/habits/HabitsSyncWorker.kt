package com.vkpdeveloper.ftw.habits

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Mirrors the canonical Habits state into `<root>/habit.json`.
 *
 * The user picks the FTW Root directory once (same picker as the money
 * log), and from then on every change in Room enqueues this worker to
 * rewrite the single snapshot file at the root.
 *
 * Shape:
 * ```
 * {
 *   "version": 1,
 *   "exportedAt": <epoch-millis>,
 *   "habits": [
 *     {
 *       "id": "...",
 *       "name": "meditate",
 *       "startDate": "2026-05-17",
 *       "enabled": true,
 *       "order": 0,
 *       "cycleStartDate": "2026-05-17",
 *       "graceUsedInCycle": false,
 *       "lastEvaluatedDate": "2026-05-19",
 *       "checkIns": [
 *         { "date": "2026-05-17", "type": "tapped", "createdAt": 1747… },
 *         { "date": "2026-05-18", "type": "graced", "createdAt": 1747… }
 *       ]
 *     }
 *   ]
 * }
 * ```
 *
 * The file is rewritten in place; we don't accumulate weekly slices
 * because habit data is small (≤5 habits × ≤365 rows/year ≈ kilobytes)
 * and the user wants the longest possible record in one place.
 */
class HabitsSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val prefs = Prefs(applicationContext)
            val rootUriRaw = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
                ?: return Result.success()
            val root = DocumentFile.fromTreeUri(applicationContext, Uri.parse(rootUriRaw))
                ?: return Result.success()
            if (!root.canWrite()) return Result.success()

            val existing = root.findFile(FILE_NAME)?.takeIf { it.isFile }
            if (existing != null) {
                val mtime = existing.lastModified().coerceAtLeast(0L)
                if (prefs.habitFileRootUri.isBlank()) {
                    // First run after install/upgrade: adopt whatever is on
                    // disk as our baseline rather than clobbering a file the
                    // user may have hand-edited/synced. Real changes from here
                    // on will mirror normally.
                    prefs.habitFileRootUri = rootUriRaw
                    prefs.habitFileLastModified = mtime
                    return Result.success()
                }
                // Edited/synced externally since we last wrote or imported it —
                // leave it untouched; the user adopts it via System → Pull.
                if (prefs.habitFileRootUri != rootUriRaw || prefs.habitFileLastModified != mtime) {
                    return Result.success()
                }
            }

            val db = HabitsDatabase.getInstance(applicationContext)
            val dao = db.habitsDao()
            val runtimeByHabit = dao.allRuntime().associateBy { it.habitId }
            val checkInsByHabit = dao.allCheckIns().groupBy { it.habitId }

            val habitsArray = JSONArray()
            for (def in HabitsRegistry.snapshot()) {
                val rt = runtimeByHabit[def.id]
                val ci = checkInsByHabit[def.id].orEmpty()
                habitsArray.put(buildHabitJson(def, rt, ci))
            }

            val payload = JSONObject()
                .put("version", 1)
                .put("exportedAt", System.currentTimeMillis())
                .put("habits", habitsArray)

            val target = existing
                ?: root.createFile("application/json", FILE_NAME)
                ?: return Result.retry()

            applicationContext.contentResolver.openOutputStream(target.uri, "wt")?.use {
                it.write(payload.toString(2).toByteArray())
            }
            prefs.habitFileRootUri = rootUriRaw
            prefs.habitFileLastModified = target.lastModified().coerceAtLeast(0L)
            Result.success()
        } catch (t: Throwable) {
            t.printStackTrace()
            Result.retry()
        }
    }

    private fun buildHabitJson(
        def: HabitDefinition,
        runtime: HabitRuntimeEntity?,
        checkIns: List<HabitCheckInEntity>,
    ): JSONObject {
        val checkInArr = JSONArray()
        for (row in checkIns.sortedBy { it.date }) {
            checkInArr.put(
                JSONObject()
                    .put("date", row.date)
                    .put("type", row.type)
                    .put("createdAt", row.createdAt)
                    .put("note", row.note ?: JSONObject.NULL)
            )
        }
        val daysArr = JSONArray()
        def.daysOfWeek.sorted().forEach { daysArr.put(it) }
        return JSONObject()
            .put("id", def.id)
            .put("name", def.name)
            .put("startDate", def.startDate)
            .put("enabled", def.enabled)
            .put("order", def.order)
            .put("daysOfWeek", daysArr)
            .put("cycleStartDate", runtime?.cycleStartDate ?: JSONObject.NULL)
            .put("graceUsedInCycle", runtime?.graceUsedInCycle ?: false)
            .put("lastEvaluatedDate", runtime?.lastEvaluatedDate ?: JSONObject.NULL)
            .put("checkIns", checkInArr)
    }

    companion object {
        const val FILE_NAME = "habit.json"
    }
}

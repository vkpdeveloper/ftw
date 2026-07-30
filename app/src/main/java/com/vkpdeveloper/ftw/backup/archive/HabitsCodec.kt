package com.vkpdeveloper.ftw.backup.archive

import android.content.Context
import androidx.room.withTransaction
import com.vkpdeveloper.ftw.habits.HabitCheckInEntity
import com.vkpdeveloper.ftw.habits.HabitRuntimeEntity
import com.vkpdeveloper.ftw.habits.HabitsDatabase
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exports `habits.db` as JSON rather than copying the SQLite file.
 *
 * The check-in history is the one piece of FTW data that exists nowhere else —
 * habit *definitions* live in `config.json`, but streaks do not — so this has to
 * be reliable. A raw file copy is not:
 *
 *  - Without the `-wal` / `-shm` sidecars a copy loses recently committed rows,
 *    and copying all three consistently needs the database closed, which we
 *    cannot guarantee while the launcher runs.
 *  - `VACUUM INTO` would fix that but needs SQLite ≥ 3.27, i.e. API 30+; minSdk
 *    here is 24.
 *  - A binary file is welded to its schema version. `HabitsDatabase` is at v2
 *    today; a v3 file restored into a v2 build crashes on open. JSON tolerates
 *    the drift (an unknown field is ignored, a missing `note` defaults to null)
 *    and stays readable inside a plain, unencrypted archive.
 */
object HabitsCodec {

    const val FILE_NAME = "habits/habits.json"
    private const val VERSION = 1
    private const val CHUNK = 500

    data class Counts(val habits: Int, val checkIns: Int)

    suspend fun export(context: Context): Pair<String, Counts> {
        val dao = HabitsDatabase.getInstance(context).habitsDao()
        val runtime = dao.allRuntime()
        val checkIns = dao.allCheckIns()

        val runtimeJson = JSONArray()
        runtime.forEach { row ->
            runtimeJson.put(
                JSONObject()
                    .put("habitId", row.habitId)
                    .put("cycleStartDate", row.cycleStartDate ?: JSONObject.NULL)
                    .put("graceUsedInCycle", row.graceUsedInCycle)
                    .put("lastEvaluatedDate", row.lastEvaluatedDate ?: JSONObject.NULL)
                    .put("updatedAt", row.updatedAt),
            )
        }

        val checkInsJson = JSONArray()
        checkIns.forEach { row ->
            checkInsJson.put(
                JSONObject()
                    .put("habitId", row.habitId)
                    .put("date", row.date)
                    .put("type", row.type)
                    .put("createdAt", row.createdAt)
                    .put("note", row.note ?: JSONObject.NULL),
            )
        }

        val text = JSONObject()
            .put("version", VERSION)
            .put("schemaVersion", 2)
            .put("runtime", runtimeJson)
            .put("checkIns", checkInsJson)
            .toString(2)

        return text to Counts(habits = runtime.size, checkIns = checkIns.size)
    }

    /**
     * Replace all habit state with the archive's. Single transaction, so a
     * failure mid-import leaves the previous history intact rather than a
     * half-merged mix of two devices.
     */
    suspend fun import(context: Context, text: String) {
        val json = JSONObject(text)
        if (json.optInt("version", 0) > VERSION) {
            throw IncompatibleBackupException(
                "This backup's habit history was written by a newer version of FTW.",
            )
        }

        val runtime = json.optJSONArray("runtime") ?: JSONArray()
        val checkIns = json.optJSONArray("checkIns") ?: JSONArray()

        val runtimeRows = (0 until runtime.length()).mapNotNull { index ->
            val row = runtime.optJSONObject(index) ?: return@mapNotNull null
            val habitId = row.optString("habitId").takeIf(String::isNotBlank) ?: return@mapNotNull null
            HabitRuntimeEntity(
                habitId = habitId,
                cycleStartDate = row.optString("cycleStartDate").takeIf(String::isNotBlank),
                graceUsedInCycle = row.optBoolean("graceUsedInCycle", false),
                lastEvaluatedDate = row.optString("lastEvaluatedDate").takeIf(String::isNotBlank),
                updatedAt = row.optLong("updatedAt"),
            )
        }

        val checkInRows = (0 until checkIns.length()).mapNotNull { index ->
            val row = checkIns.optJSONObject(index) ?: return@mapNotNull null
            val habitId = row.optString("habitId").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val date = row.optString("date").takeIf(String::isNotBlank) ?: return@mapNotNull null
            HabitCheckInEntity(
                habitId = habitId,
                date = date,
                type = row.optString("type").takeIf(String::isNotBlank) ?: HabitCheckInEntity.TYPE_TAPPED,
                createdAt = row.optLong("createdAt"),
                note = row.optString("note").takeIf(String::isNotBlank),
            )
        }

        val database = HabitsDatabase.getInstance(context)
        val dao = database.habitsDao()
        database.withTransaction {
            dao.deleteAllCheckIns()
            dao.deleteAllRuntime()
            runtimeRows.forEach { dao.upsertRuntime(it) }
            checkInRows.chunked(CHUNK).forEach { dao.upsertCheckIns(it) }
        }
    }
}

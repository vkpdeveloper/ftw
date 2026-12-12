package com.vkpdeveloper.ftw.backup.archive

import android.content.Context
import androidx.room.withTransaction
import com.vkpdeveloper.ftw.habits.HabitCheckInEntity
import com.vkpdeveloper.ftw.habits.HabitsDatabase
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exports `habits.db` as JSON rather than copying the SQLite file.
 *
 * The check-in history is the one piece of FTW data that exists nowhere else —
 * habit *definitions* live in `config.json`, but the days you marked done do
 * not — so this has to be reliable. A raw file copy is not:
 *
 *  - Without the `-wal` / `-shm` sidecars a copy loses recently committed rows,
 *    and copying all three consistently needs the database closed, which we
 *    cannot guarantee while the launcher runs.
 *  - `VACUUM INTO` would fix that but needs SQLite ≥ 3.27, i.e. API 30+; minSdk
 *    here is 24.
 *  - A binary file is welded to its schema version. `HabitsDatabase` is at v3
 *    today; a v4 file restored into a v3 build crashes on open. JSON tolerates
 *    the drift (an unknown field is ignored, a missing `note` defaults to null)
 *    and stays readable inside a plain, unencrypted archive.
 *
 * Archives written before v3 also carry a `runtime` array — the old 21-day
 * cycle/grace bookkeeping. It's ignored on import: the done/elapsed tally is
 * derived from the check-ins.
 */
object HabitsCodec {

    const val FILE_NAME = "habits/habits.json"
    private const val VERSION = 1
    private const val CHUNK = 500

    data class Counts(val habits: Int, val checkIns: Int)

    suspend fun export(context: Context): Pair<String, Counts> {
        val dao = HabitsDatabase.getInstance(context).habitsDao()
        val checkIns = dao.allCheckIns()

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
            .put("schemaVersion", 3)
            .put("checkIns", checkInsJson)
            .toString(2)

        return text to Counts(
            habits = checkIns.map { it.habitId }.distinct().size,
            checkIns = checkIns.size,
        )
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
                "This backup's habit history was written by a newer version of CalmOS.",
            )
        }

        // Pre-v3 archives also carry a "runtime" array (21-day cycle state).
        // Deliberately ignored — that table no longer exists.
        val checkIns = json.optJSONArray("checkIns") ?: JSONArray()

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
            checkInRows.chunked(CHUNK).forEach { dao.upsertCheckIns(it) }
        }
    }
}

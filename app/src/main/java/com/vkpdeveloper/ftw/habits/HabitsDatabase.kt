package com.vkpdeveloper.ftw.habits

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

// ── Entities ──────────────────────────────────────────────────────────────────

/**
 * Per-habit runtime state. The user-facing definition lives in
 * `config.json`; this row tracks the moving parts of an active 21-day cycle.
 *
 *  - [cycleStartDate]: yyyy-MM-dd of "day 1" of the current cycle. Lazily set
 *    to the date of the first TAPPED check-in. Advances to the day after a
 *    completed cycle, or the day after a hard reset.
 *  - [graceUsedInCycle]: true if the one-grace-day has already been consumed
 *    in the current cycle.
 *  - [lastEvaluatedDate]: yyyy-MM-dd of the last day the rollover algorithm
 *    has processed. Lets us idempotently skip past days we've already
 *    materialised graced check-ins or hard resets for.
 */
@Entity(tableName = "habit_runtime")
data class HabitRuntimeEntity(
    @PrimaryKey val habitId: String,
    val cycleStartDate: String?,
    val graceUsedInCycle: Boolean,
    val lastEvaluatedDate: String?,
    val updatedAt: Long,
)

/**
 * One row per (habit, day). Source of truth for what happened. GRACED rows
 * are written by the rollover algorithm when a missed day is forgiven via
 * the one-per-cycle grace.
 */
@Entity(
    tableName = "habit_check_ins",
    primaryKeys = ["habitId", "date"],
    indices = [Index("habitId"), Index("date")],
)
data class HabitCheckInEntity(
    val habitId: String,
    val date: String,        // yyyy-MM-dd
    val type: String,        // "tapped" | "graced"
    val createdAt: Long,
    /** "How did it go?" note captured after marking done; null when the habit doesn't ask or the user dismissed. */
    val note: String? = null,
) {
    companion object {
        const val TYPE_TAPPED = "tapped"
        const val TYPE_GRACED = "graced"
    }
}

// ── DAO ───────────────────────────────────────────────────────────────────────

@Dao
interface HabitsDao {

    // runtime
    @Query("SELECT * FROM habit_runtime WHERE habitId = :id LIMIT 1")
    suspend fun runtime(id: String): HabitRuntimeEntity?

    @Query("SELECT * FROM habit_runtime")
    suspend fun allRuntime(): List<HabitRuntimeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRuntime(row: HabitRuntimeEntity)

    @Query("DELETE FROM habit_runtime WHERE habitId = :id")
    suspend fun deleteRuntime(id: String)

    @Query("DELETE FROM habit_runtime")
    suspend fun deleteAllRuntime()

    // check-ins
    @Query("SELECT * FROM habit_check_ins WHERE habitId = :id ORDER BY date ASC")
    suspend fun checkIns(id: String): List<HabitCheckInEntity>

    @Query("SELECT * FROM habit_check_ins ORDER BY habitId ASC, date ASC")
    suspend fun allCheckIns(): List<HabitCheckInEntity>

    @Query("SELECT * FROM habit_check_ins WHERE habitId = :id AND date = :day LIMIT 1")
    suspend fun checkIn(id: String, day: String): HabitCheckInEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCheckIn(row: HabitCheckInEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCheckIns(rows: List<HabitCheckInEntity>)

    @Query("UPDATE habit_check_ins SET note = :note WHERE habitId = :id AND date = :day")
    suspend fun updateCheckInNote(id: String, day: String, note: String?)

    @Query("DELETE FROM habit_check_ins WHERE habitId = :id AND date = :day")
    suspend fun deleteCheckIn(id: String, day: String)

    @Query("DELETE FROM habit_check_ins WHERE habitId = :id")
    suspend fun deleteCheckIns(id: String)

    @Query("DELETE FROM habit_check_ins")
    suspend fun deleteAllCheckIns()

    /**
     * Bumped whenever any row in habit_check_ins changes. Used by the home
     * screen to repaint the day-sentence as soon as a tap lands.
     */
    @Query("SELECT MAX(createdAt) FROM habit_check_ins")
    fun observeLatestCheckInTimestamp(): Flow<Long?>
}

// ── Database ──────────────────────────────────────────────────────────────────

@Database(
    entities = [HabitRuntimeEntity::class, HabitCheckInEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class HabitsDatabase : RoomDatabase() {
    abstract fun habitsDao(): HabitsDao

    companion object {
        @Volatile
        private var INSTANCE: HabitsDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE habit_check_ins ADD COLUMN note TEXT")
            }
        }

        fun getInstance(context: Context): HabitsDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    HabitsDatabase::class.java,
                    "habits.db",
                ).addMigrations(MIGRATION_1_2).build().also { INSTANCE = it }
            }
    }
}

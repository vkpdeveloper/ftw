package com.vkpdeveloper.ftw.habits

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

// ── Entities ──────────────────────────────────────────────────────────────────

/**
 * One row per (habit, day). The only stored habit state, and the source of
 * truth for what happened: a row means the user marked that day done.
 *
 * [TYPE_GRACED] is a legacy value written by the old 21-day streak engine,
 * which forgave one missed day per cycle. Nothing writes it any more and it
 * doesn't count as a done day; rows are kept so old history stays intact.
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
    entities = [HabitCheckInEntity::class],
    version = 3,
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

        /**
         * Drops `habit_runtime`. Habits no longer run 21-day cycles with a
         * grace day, so there is no derived state to carry: the done/elapsed
         * tally is recomputed from `habit_check_ins` on every read.
         */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS habit_runtime")
            }
        }

        fun getInstance(context: Context): HabitsDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    HabitsDatabase::class.java,
                    "habits.db",
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build().also { INSTANCE = it }
            }
    }
}

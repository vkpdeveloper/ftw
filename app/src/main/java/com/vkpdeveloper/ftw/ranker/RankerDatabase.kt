package com.vkpdeveloper.ftw.ranker

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

// ── Entities ──────────────────────────────────────────────────────────────────

@Entity(tableName = "selection_events")
data class SelectionEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val itemId: String,
    val itemType: String,        // "app" | "contact" | "smart"
    val query: String,
    val rankAtSelection: Int,
    val visibleItems: String,    // JSON array of itemIds visible at time of tap
    val timestamp: Long
)

@Entity(tableName = "transitions", primaryKeys = ["previousItem", "nextItem"])
data class TransitionRecord(
    val previousItem: String,
    val nextItem: String,
    val count: Int = 0
)

/**
 * A user-defined search alias for an app. One row per (package, alias) pair so
 * an app can have multiple aliases. Durable mirror of the live alias store in
 * Prefs — survives a cleared Prefs and can be reloaded later.
 */
@Entity(tableName = "app_aliases", primaryKeys = ["packageName", "alias"])
data class AppAliasEntity(
    val packageName: String,
    val alias: String,
)

// ── DAOs ──────────────────────────────────────────────────────────────────────

@Dao
interface SelectionEventDao {
    @Insert
    suspend fun insert(event: SelectionEvent)

    @Query("DELETE FROM selection_events WHERE timestamp < :cutoff")
    suspend fun pruneOlderThan(cutoff: Long)

    @Query("SELECT COUNT(*) FROM selection_events")
    suspend fun count(): Int

    @Query("SELECT itemId, timestamp FROM selection_events WHERE itemType = 'app' AND timestamp > :since")
    suspend fun appOpensSince(since: Long): List<AppOpen>
}

/** An app opened from the drawer, for the next-app hint. */
data class AppOpen(val itemId: String, val timestamp: Long)

@Dao
interface TransitionDao {
    @Query("SELECT * FROM transitions WHERE previousItem = :prev")
    suspend fun getTransitionsFrom(prev: String): List<TransitionRecord>

    @Query("SELECT count FROM transitions WHERE previousItem = :prev AND nextItem = :next")
    suspend fun getCount(prev: String, next: String): Int?

    @Query("""
        INSERT INTO transitions (previousItem, nextItem, count) VALUES (:prev, :next, 1)
        ON CONFLICT(previousItem, nextItem) DO UPDATE SET count = count + 1
    """)
    suspend fun upsert(prev: String, next: String)

    /** Strongest app-to-app chains overall, for the usage-patterns tool. */
    @Query("SELECT * FROM transitions WHERE count >= :minCount ORDER BY count DESC LIMIT :limit")
    suspend fun topTransitions(minCount: Int, limit: Int): List<TransitionRecord>
}

@Dao
interface AppAliasDao {
    @Query("SELECT * FROM app_aliases")
    suspend fun getAll(): List<AppAliasEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(aliases: List<AppAliasEntity>)

    @Query("DELETE FROM app_aliases WHERE packageName = :packageName")
    suspend fun deleteForPackage(packageName: String)
}

// ── Database ──────────────────────────────────────────────────────────────────

@Database(
    entities = [SelectionEvent::class, TransitionRecord::class, AppAliasEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class RankerDatabase : RoomDatabase() {
    abstract fun selectionEventDao(): SelectionEventDao
    abstract fun transitionDao(): TransitionDao
    abstract fun appAliasDao(): AppAliasDao

    companion object {
        @Volatile private var INSTANCE: RankerDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `app_aliases` " +
                        "(`packageName` TEXT NOT NULL, `alias` TEXT NOT NULL, " +
                        "PRIMARY KEY(`packageName`, `alias`))"
                )
            }
        }

        fun getInstance(context: Context): RankerDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    RankerDatabase::class.java,
                    "ranker.db"
                ).addMigrations(MIGRATION_1_2).build().also { INSTANCE = it }
            }
    }
}

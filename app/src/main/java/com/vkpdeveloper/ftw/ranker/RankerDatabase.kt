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

// ── DAOs ──────────────────────────────────────────────────────────────────────

@Dao
interface SelectionEventDao {
    @Insert
    suspend fun insert(event: SelectionEvent)

    @Query("DELETE FROM selection_events WHERE timestamp < :cutoff")
    suspend fun pruneOlderThan(cutoff: Long)

    @Query("SELECT COUNT(*) FROM selection_events")
    suspend fun count(): Int
}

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
}

// ── Database ──────────────────────────────────────────────────────────────────

@Database(entities = [SelectionEvent::class, TransitionRecord::class], version = 1, exportSchema = false)
abstract class RankerDatabase : RoomDatabase() {
    abstract fun selectionEventDao(): SelectionEventDao
    abstract fun transitionDao(): TransitionDao

    companion object {
        @Volatile private var INSTANCE: RankerDatabase? = null

        fun getInstance(context: Context): RankerDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    RankerDatabase::class.java,
                    "ranker.db"
                ).build().also { INSTANCE = it }
            }
    }
}

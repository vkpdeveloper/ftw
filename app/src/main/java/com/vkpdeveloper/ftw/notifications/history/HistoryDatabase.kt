package com.vkpdeveloper.ftw.notifications.history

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

/**
 * One line a notification showed: a single chat message, or the title and
 * text of anything else. [hash] makes a re-posted notification (a new
 * message re-posts the whole chat) land once.
 */
@Entity(tableName = "notes", indices = [Index(value = ["hash"], unique = true), Index("postedAt")])
data class HistoryNote(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pkg: String,
    /** Chat or group name for messages, the title otherwise. */
    val conversation: String,
    /** Who wrote it; blank when the app didn't say. */
    val sender: String,
    val text: String,
    val postedAt: Long,
    val isMessage: Boolean,
    val isGroup: Boolean,
    val category: String,
    val key: String,
    val shortcutId: String,
    val hash: String,
)

@Dao
interface HistoryDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(notes: List<HistoryNote>)

    @Query("SELECT * FROM notes WHERE postedAt >= :since ORDER BY postedAt DESC LIMIT :limit")
    suspend fun since(since: Long, limit: Int): List<HistoryNote>

    @Query("SELECT * FROM notes WHERE pkg = :pkg AND conversation = :conversation AND postedAt >= :since ORDER BY postedAt ASC LIMIT :limit")
    suspend fun conversation(pkg: String, conversation: String, since: Long, limit: Int): List<HistoryNote>

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun byId(id: Long): HistoryNote?

    @Query("DELETE FROM notes WHERE postedAt < :before")
    suspend fun pruneBefore(before: Long)

    @Query("DELETE FROM notes WHERE pkg = :pkg")
    suspend fun deletePackage(pkg: String)

    @Query("DELETE FROM notes")
    suspend fun clear()

    @Query("SELECT COUNT(*) FROM notes")
    suspend fun count(): Int
}

@Database(entities = [HistoryNote::class], version = 1, exportSchema = false)
abstract class HistoryDatabase : RoomDatabase() {
    abstract fun dao(): HistoryDao

    companion object {
        @Volatile private var instance: HistoryDatabase? = null

        fun get(context: Context): HistoryDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    HistoryDatabase::class.java,
                    "notification_history.db",
                ).fallbackToDestructiveMigration(true).build().also { instance = it }
            }
    }
}

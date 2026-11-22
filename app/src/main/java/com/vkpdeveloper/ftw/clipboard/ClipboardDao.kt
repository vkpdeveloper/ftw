package com.vkpdeveloper.ftw.clipboard

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ClipboardDao {
    @Query("SELECT * FROM clipboard_history ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<ClipboardEntry>>

    @Query("SELECT * FROM clipboard_history ORDER BY timestamp DESC LIMIT 1")
    suspend fun latest(): ClipboardEntry?

    @Query("SELECT * FROM clipboard_history WHERE image = :image LIMIT 1")
    suspend fun findImage(image: String): ClipboardEntry?

    @Query("SELECT image FROM clipboard_history WHERE image IS NOT NULL")
    suspend fun images(): List<String>

    @Insert
    suspend fun insert(entry: ClipboardEntry): Long

    @Query("UPDATE clipboard_history SET timestamp = :timestamp WHERE id = :id")
    suspend fun touch(id: Long, timestamp: Long)

    @Query("DELETE FROM clipboard_history WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM clipboard_history WHERE timestamp < :cutoff")
    suspend fun pruneOlderThan(cutoff: Long)

    @Query(
        """
        DELETE FROM clipboard_history
        WHERE id NOT IN (
            SELECT id FROM clipboard_history ORDER BY timestamp DESC LIMIT :keep
        )
        """
    )
    suspend fun pruneToCap(keep: Int)

    @Query("DELETE FROM clipboard_history")
    suspend fun clear()
}

package com.vkpdeveloper.ftw.clipboard

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ClipboardDao {
    @Query("SELECT * FROM clipboard_history ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<ClipboardEntry>>

    @Query("SELECT text FROM clipboard_history ORDER BY timestamp DESC LIMIT 1")
    suspend fun latestText(): String?

    @Insert
    suspend fun insert(entry: ClipboardEntry): Long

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

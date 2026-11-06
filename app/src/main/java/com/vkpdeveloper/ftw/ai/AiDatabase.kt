package com.vkpdeveloper.ftw.ai

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * One model request: what it cost (Usage) and what left the phone (Activity).
 * [sent] is a short plain description ("Your question, 3 spends"), never the
 * full text.
 */
@Entity(tableName = "ai_requests")
data class AiRequestEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val surface: String,
    val provider: String,
    val model: String,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val sent: String,
    /** Numbers and codes swapped for placeholders before sending (N15). */
    val hidden: Int = 0,
    /** True when the request never left the phone. */
    val local: Boolean = false,
)

/** Something AI changed, with how to put it back while that is still possible. */
@Entity(tableName = "ai_receipts")
data class AiReceiptEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val surface: String,
    val text: String,
    val undoKind: String? = null,
    val undoArgs: String? = null,
    val undone: Boolean = false,
)

/** A "Report answer" from a long-press on an AI answer. Kept on the phone. */
@Entity(tableName = "ai_reports")
data class AiReportEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val surface: String,
    val reason: String,
    val note: String,
    val question: String,
    val answer: String,
)

@Dao
interface AiDao {
    @Insert
    suspend fun insertRequest(entry: AiRequestEntry): Long

    @Query("SELECT COUNT(*) FROM ai_requests WHERE at >= :since")
    suspend fun requestCountSince(since: Long): Int

    @Query("SELECT * FROM ai_requests WHERE at >= :since ORDER BY at DESC")
    suspend fun requestsSince(since: Long): List<AiRequestEntry>

    @Query("DELETE FROM ai_requests WHERE at < :before")
    suspend fun pruneRequests(before: Long)

    @Query("DELETE FROM ai_requests")
    suspend fun clearRequests()

    @Insert
    suspend fun insertReceipt(entry: AiReceiptEntry): Long

    @Query("SELECT * FROM ai_receipts WHERE id = :id")
    suspend fun receipt(id: Long): AiReceiptEntry?

    @Query("SELECT * FROM ai_receipts WHERE at >= :since ORDER BY at DESC")
    suspend fun receiptsSince(since: Long): List<AiReceiptEntry>

    @Query("UPDATE ai_receipts SET undone = 1 WHERE id = :id")
    suspend fun markUndone(id: Long)

    @Query("DELETE FROM ai_receipts WHERE at < :before")
    suspend fun pruneReceipts(before: Long)

    @Query("DELETE FROM ai_receipts")
    suspend fun clearReceipts()

    @Insert
    suspend fun insertReport(entry: AiReportEntry): Long

    @Query("SELECT * FROM ai_reports ORDER BY at DESC")
    suspend fun reports(): List<AiReportEntry>
}

/** Own file (ai.db) so AI tables never force a migration on another feature's database. */
@Database(
    entities = [AiRequestEntry::class, AiReceiptEntry::class, AiReportEntry::class],
    version = 1,
    exportSchema = false,
)
abstract class AiDatabase : RoomDatabase() {
    abstract fun dao(): AiDao

    companion object {
        @Volatile
        private var instance: AiDatabase? = null

        fun get(context: Context): AiDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(context.applicationContext, AiDatabase::class.java, "ai.db")
                    .fallbackToDestructiveMigration(true)
                    .build()
                    .also { instance = it }
            }
    }
}

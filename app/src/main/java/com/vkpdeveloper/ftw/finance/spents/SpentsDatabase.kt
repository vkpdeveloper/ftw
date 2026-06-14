package com.vkpdeveloper.ftw.finance.spents

import android.content.Context
import androidx.room.ColumnInfo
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
import kotlinx.coroutines.flow.Flow

// ── Entities ──────────────────────────────────────────────────────────────────

/**
 * Cache row for a transaction parsed from a weekly finance JSON file.
 *
 * The canonical source of truth remains the JSON file at
 * `<root>/finance/{weekStart}_{weekEnd}.json`. Every column here is derivable
 * from that JSON; this table is fully rebuildable.
 */
@Entity(
    tableName = "spents_transactions",
    indices = [
        Index("weekStart"),
        Index("day"),
        Index("merchant"),
        Index("category"),
        Index("accountId"),
    ],
)
data class SpentTransactionEntity(
    @PrimaryKey val transactionHash: String,
    val id: String,
    val weekStart: String,           // yyyy-MM-dd, Monday
    val weekEnd: String,             // yyyy-MM-dd, Sunday
    val day: String,                 // yyyy-MM-dd
    val smsReceivedAt: Long,
    val amount: Double,
    val detectedAmount: Double,
    val currency: String,
    val type: String,                // "debit" | "credit" | etc.
    val category: String,
    val merchant: String,
    val accountId: String,
    val accountLast4: String,
    val bankName: String,
    val paymentRail: String,
    val upiMode: String,
    val reference: String,
    val remark: String,
    val source: String,
    val amountConfirmed: Boolean,
)

/**
 * One row per weekly JSON file we have synced. Used to detect changes.
 */
@Entity(tableName = "spents_file_state")
data class FileStateEntity(
    @PrimaryKey val weekStart: String,
    val fileName: String,
    val length: Long,
    val lastModified: Long,
    val sha256: String,
    val syncedAt: Long,
)

// ── Aggregation result holders ────────────────────────────────────────────────

data class CategorySum(
    @ColumnInfo(name = "category") val category: String,
    @ColumnInfo(name = "total") val total: Double,
)

data class MerchantSum(
    @ColumnInfo(name = "merchant") val merchant: String,
    @ColumnInfo(name = "total") val total: Double,
)

data class AccountSum(
    @ColumnInfo(name = "bankName") val bankName: String,
    @ColumnInfo(name = "accountId") val accountId: String,
    @ColumnInfo(name = "accountLast4") val accountLast4: String,
    @ColumnInfo(name = "total") val total: Double,
)

data class CategoryAccountSum(
    @ColumnInfo(name = "category") val category: String,
    @ColumnInfo(name = "bankName") val bankName: String,
    @ColumnInfo(name = "accountId") val accountId: String,
    @ColumnInfo(name = "accountLast4") val accountLast4: String,
    @ColumnInfo(name = "total") val total: Double,
)

// ── DAOs ──────────────────────────────────────────────────────────────────────

@Dao
interface SpentsDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<SpentTransactionEntity>)

    @Query("DELETE FROM spents_transactions WHERE weekStart = :weekStart")
    suspend fun deleteWeek(weekStart: String)

    @Query("DELETE FROM spents_transactions")
    suspend fun deleteAll()

    @Query(
        """
        SELECT COALESCE(SUM(amount), 0)
        FROM spents_transactions
        WHERE day = :day AND type = 'debit' AND LOWER(category) NOT IN ('investment', 'savings', 'self')
        """
    )
    fun observeDailySpend(day: String): Flow<Double>

    @Query(
        """
        SELECT COALESCE(SUM(amount), 0)
        FROM spents_transactions
        WHERE weekStart = :weekStart AND type = 'debit' AND LOWER(category) NOT IN ('investment', 'savings', 'self')
        """
    )
    fun observeWeeklySpend(weekStart: String): Flow<Double>

    @Query(
        """
        SELECT merchant AS merchant, SUM(amount) AS total
        FROM spents_transactions
        WHERE weekStart = :weekStart AND type = 'debit' AND LOWER(category) NOT IN ('investment', 'savings', 'self')
        GROUP BY merchant
        ORDER BY total DESC
        """
    )
    fun observeWeeklyByMerchant(weekStart: String): Flow<List<MerchantSum>>

    @Query(
        """
        SELECT category AS category, SUM(amount) AS total
        FROM spents_transactions
        WHERE weekStart = :weekStart AND type = 'debit' AND LOWER(category) NOT IN ('investment', 'savings', 'self')
        GROUP BY category
        ORDER BY total DESC
        """
    )
    fun observeWeeklyByCategory(weekStart: String): Flow<List<CategorySum>>

    /** Earliest transaction day on record (lexicographic min of yyyy-MM-dd), or null if empty. */
    @Query("SELECT MIN(day) FROM spents_transactions")
    fun observeEarliestDay(): Flow<String?>

    @Query(
        """
        SELECT COALESCE(SUM(amount), 0)
        FROM spents_transactions
        WHERE day BETWEEN :startDay AND :endDay AND type = 'debit'
            AND LOWER(category) NOT IN ('investment', 'savings', 'self')
        """
    )
    fun observeRangeSpend(startDay: String, endDay: String): Flow<Double>

    @Query(
        """
        SELECT merchant AS merchant, SUM(amount) AS total
        FROM spents_transactions
        WHERE day BETWEEN :startDay AND :endDay AND type = 'debit'
            AND LOWER(category) NOT IN ('investment', 'savings', 'self')
        GROUP BY merchant
        ORDER BY total DESC
        """
    )
    fun observeRangeByMerchant(startDay: String, endDay: String): Flow<List<MerchantSum>>

    @Query(
        """
        SELECT category AS category, SUM(amount) AS total
        FROM spents_transactions
        WHERE day BETWEEN :startDay AND :endDay AND type = 'debit'
            AND LOWER(category) NOT IN ('investment', 'savings', 'self')
        GROUP BY category
        ORDER BY total DESC
        """
    )
    fun observeRangeByCategory(startDay: String, endDay: String): Flow<List<CategorySum>>

    @Query(
        """
        SELECT COALESCE(SUM(amount), 0)
        FROM spents_transactions
        WHERE day BETWEEN :startDay AND :endDay
            AND type = 'credit'
            AND LOWER(category) NOT IN ('investment', 'savings', 'self')
        """
    )
    fun observeMonthlyIncome(startDay: String, endDay: String): Flow<Double>

    @Query(
        """
        SELECT COALESCE(SUM(amount), 0)
        FROM spents_transactions
        WHERE day BETWEEN :startDay AND :endDay
            AND type = 'debit'
            AND LOWER(category) = 'investment'
        """
    )
    fun observeMonthlyInvestment(startDay: String, endDay: String): Flow<Double>

    @Query(
        """
        SELECT COALESCE(SUM(amount), 0)
        FROM spents_transactions
        WHERE day BETWEEN :startDay AND :endDay
            AND type = 'debit'
            AND LOWER(category) = 'savings'
        """
    )
    fun observeMonthlySavings(startDay: String, endDay: String): Flow<Double>

    @Query(
        """
        SELECT *
        FROM spents_transactions
        WHERE day BETWEEN :startDay AND :endDay
        ORDER BY day ASC, smsReceivedAt ASC
        """
    )
    suspend fun monthlyTransactions(startDay: String, endDay: String): List<SpentTransactionEntity>

    @Query(
        """
        SELECT category AS category, SUM(amount) AS total
        FROM spents_transactions
        WHERE day BETWEEN :startDay AND :endDay
            AND type = 'debit'
            AND LOWER(category) NOT IN ('investment', 'savings', 'self')
        GROUP BY category
        ORDER BY total DESC
        """
    )
    suspend fun monthlySpendByCategory(startDay: String, endDay: String): List<CategorySum>

    @Query(
        """
        SELECT merchant AS merchant, SUM(amount) AS total
        FROM spents_transactions
        WHERE day BETWEEN :startDay AND :endDay
            AND type = 'debit'
            AND LOWER(category) NOT IN ('investment', 'savings', 'self')
        GROUP BY merchant
        ORDER BY total DESC
        """
    )
    suspend fun monthlySpendByMerchant(startDay: String, endDay: String): List<MerchantSum>

    @Query(
        """
        SELECT bankName AS bankName, accountId AS accountId, accountLast4 AS accountLast4, SUM(amount) AS total
        FROM spents_transactions
        WHERE day BETWEEN :startDay AND :endDay
            AND type = 'debit'
            AND LOWER(category) NOT IN ('investment', 'savings', 'self')
        GROUP BY bankName, accountId, accountLast4
        ORDER BY total DESC
        """
    )
    suspend fun monthlySpendByAccount(startDay: String, endDay: String): List<AccountSum>

    @Query(
        """
        SELECT category AS category, bankName AS bankName, accountId AS accountId, accountLast4 AS accountLast4, SUM(amount) AS total
        FROM spents_transactions
        WHERE day BETWEEN :startDay AND :endDay
            AND type = 'debit'
            AND LOWER(category) NOT IN ('investment', 'savings', 'self')
        GROUP BY category, bankName, accountId, accountLast4
        ORDER BY total DESC
        """
    )
    suspend fun monthlySpendByCategoryAndAccount(startDay: String, endDay: String): List<CategoryAccountSum>
}

@Dao
interface FileStateDao {

    @Query("SELECT * FROM spents_file_state WHERE weekStart = :weekStart LIMIT 1")
    suspend fun get(weekStart: String): FileStateEntity?

    @Query("SELECT * FROM spents_file_state")
    suspend fun all(): List<FileStateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: FileStateEntity)

    @Query("DELETE FROM spents_file_state WHERE weekStart = :weekStart")
    suspend fun delete(weekStart: String)

    @Query("DELETE FROM spents_file_state")
    suspend fun deleteAll()
}

// ── Database ──────────────────────────────────────────────────────────────────

@Database(
    entities = [SpentTransactionEntity::class, FileStateEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class SpentsDatabase : RoomDatabase() {
    abstract fun spentsDao(): SpentsDao
    abstract fun fileStateDao(): FileStateDao

    companion object {
        @Volatile
        private var INSTANCE: SpentsDatabase? = null

        fun getInstance(context: Context): SpentsDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SpentsDatabase::class.java,
                    "spents.db",
                ).build().also { INSTANCE = it }
            }
    }
}

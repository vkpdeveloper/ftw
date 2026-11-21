package com.vkpdeveloper.ftw.ranker

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.annotation.VisibleForTesting
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

// ── Entities ──────────────────────────────────────────────────────────────────
//
// Search's usage counts. Every count fades with a two-week half-life: a row
// holds its value as of [lastAt] and is faded to now when read (see Fade).

/** Opens of one result, in total and per six-hour part of the day (h0 = 00:00 to 05:59). */
@Entity(tableName = "usage", primaryKeys = ["itemId"])
data class Usage(
    val itemId: String,
    val opens: Double,
    val h0: Double,
    val h1: Double,
    val h2: Double,
    val h3: Double,
    val lastAt: Long,
) {
    fun hour(bucket: Int): Double = when (bucket) {
        0 -> h0
        1 -> h1
        2 -> h2
        else -> h3
    }
}

/** Opens of [next] right after [prev]. */
@Entity(tableName = "usage_after", primaryKeys = ["prev", "next"])
data class After(val prev: String, val next: String, val count: Double, val lastAt: Long)

/**
 * Picks after typing [prefix], at most three letters, normalized. An empty
 * [itemId] counts searches closed without a pick.
 */
@Entity(tableName = "usage_prefix", primaryKeys = ["prefix", "itemId"])
data class Prefix(val prefix: String, val itemId: String, val count: Double, val lastAt: Long)

/** How often the pick was the first row, per letters typed (3 means 3 or more). */
@Entity(tableName = "search_hits", primaryKeys = ["letters"])
data class SearchHits(val letters: Int, val picks: Int, val firstRow: Int)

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
interface UsageDao {
    @Query("SELECT * FROM usage")
    suspend fun usage(): List<Usage>

    @Query("SELECT * FROM usage_after")
    suspend fun after(): List<After>

    @Query("SELECT * FROM usage_prefix")
    suspend fun prefixes(): List<Prefix>

    @Query("SELECT * FROM search_hits ORDER BY letters")
    suspend fun hits(): List<SearchHits>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putUsage(rows: List<Usage>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAfter(rows: List<After>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPrefixes(rows: List<Prefix>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putHits(row: SearchHits)

    @Query("DELETE FROM usage WHERE lastAt < :before")
    suspend fun dropUsageOlderThan(before: Long)

    @Query("DELETE FROM usage_after WHERE lastAt < :before")
    suspend fun dropAfterOlderThan(before: Long)

    @Query("DELETE FROM usage_prefix WHERE lastAt < :before")
    suspend fun dropPrefixesOlderThan(before: Long)

    @Query("DELETE FROM usage")
    suspend fun clearUsage()

    @Query("DELETE FROM usage_after")
    suspend fun clearAfter()

    @Query("DELETE FROM usage_prefix")
    suspend fun clearPrefixes()

    @Query("DELETE FROM search_hits")
    suspend fun clearHits()

    @Transaction
    suspend fun clearAll() {
        clearUsage()
        clearAfter()
        clearPrefixes()
        clearHits()
    }

    /** Replaces opens and the after-last counts, as a restore does. Prefixes and hits stay. */
    @Transaction
    suspend fun replaceOpens(usage: List<Usage>, after: List<After>) {
        clearUsage()
        clearAfter()
        putUsage(usage)
        putAfter(after)
    }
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
    entities = [Usage::class, After::class, Prefix::class, SearchHits::class, AppAliasEntity::class],
    version = 3,
    exportSchema = false,
)
abstract class RankerDatabase : RoomDatabase() {
    abstract fun usageDao(): UsageDao
    abstract fun appAliasDao(): AppAliasDao

    companion object {
        const val NAME = "ranker.db"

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

        /**
         * v2 kept every typed query (selection_events) and lifetime app-to-app
         * counts (transitions) for a model that is gone. The counts move to
         * usage_after, the queries leave only their first three letters in
         * usage_prefix, then both old tables are dropped.
         */
        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val now = System.currentTimeMillis()
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `usage` (`itemId` TEXT NOT NULL, `opens` REAL NOT NULL, " +
                        "`h0` REAL NOT NULL, `h1` REAL NOT NULL, `h2` REAL NOT NULL, `h3` REAL NOT NULL, " +
                        "`lastAt` INTEGER NOT NULL, PRIMARY KEY(`itemId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `usage_after` (`prev` TEXT NOT NULL, `next` TEXT NOT NULL, " +
                        "`count` REAL NOT NULL, `lastAt` INTEGER NOT NULL, PRIMARY KEY(`prev`, `next`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `usage_prefix` (`prefix` TEXT NOT NULL, `itemId` TEXT NOT NULL, " +
                        "`count` REAL NOT NULL, `lastAt` INTEGER NOT NULL, PRIMARY KEY(`prefix`, `itemId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `search_hits` (`letters` INTEGER NOT NULL, `picks` INTEGER NOT NULL, " +
                        "`firstRow` INTEGER NOT NULL, PRIMARY KEY(`letters`))"
                )

                val after = HashMap<Pair<String, String>, Double>()
                db.query("SELECT previousItem, nextItem, count FROM transitions").use { c ->
                    while (c.moveToNext()) {
                        val prev = UsageIds.fromLegacy(c.getString(0)) ?: continue
                        val next = UsageIds.fromLegacy(c.getString(1)) ?: continue
                        after.merge(prev to next, c.getInt(2).toDouble(), Double::plus)
                    }
                }
                after.forEach { (pair, count) ->
                    db.insert("usage_after", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply {
                        put("prev", pair.first)
                        put("next", pair.second)
                        put("count", count)
                        put("lastAt", now)
                    })
                }

                val prefixes = HashMap<Pair<String, String>, Double>()
                db.query("SELECT itemId, query, timestamp FROM selection_events").use { c ->
                    while (c.moveToNext()) {
                        val id = UsageIds.fromLegacy(c.getString(0)) ?: continue
                        val weight = Fade.factor(c.getLong(2), now)
                        for (prefix in UsageSnapshot.prefixesOf(c.getString(1))) {
                            prefixes.merge(prefix to id, weight, Double::plus)
                        }
                    }
                }
                prefixes.forEach { (pair, count) ->
                    db.insert("usage_prefix", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply {
                        put("prefix", pair.first)
                        put("itemId", pair.second)
                        put("count", count)
                        put("lastAt", now)
                    })
                }

                db.execSQL("DROP TABLE IF EXISTS `selection_events`")
                db.execSQL("DROP TABLE IF EXISTS `transitions`")
            }
        }

        internal val MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3)

        /** Tests: the next [getInstance] opens the database fresh. */
        @VisibleForTesting
        internal fun closeForTest() = synchronized(this) {
            INSTANCE?.close()
            INSTANCE = null
        }

        fun getInstance(context: Context): RankerDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    RankerDatabase::class.java,
                    NAME
                ).addMigrations(*MIGRATIONS).build().also { INSTANCE = it }
            }
    }
}

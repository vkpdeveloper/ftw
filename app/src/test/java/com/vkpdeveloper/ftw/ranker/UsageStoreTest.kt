package com.vkpdeveloper.ftw.ranker

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.backup.archive.UsageCodec
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UsageStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val whatsapp = "app:com.whatsapp|0"

    @Before
    fun fresh() {
        UsageStore.closeForTest()
        context.deleteDatabase(RankerDatabase.NAME)
    }

    @After
    fun close() = UsageStore.closeForTest()

    @Test
    fun `version 2 data moves into the new tables and the typed queries are gone`() = runBlocking {
        val path = context.getDatabasePath(RankerDatabase.NAME).apply { parentFile?.mkdirs() }
        val now = System.currentTimeMillis()
        // Exactly what Room created for version 2.
        SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
            db.execSQL(
                "CREATE TABLE `selection_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `itemId` TEXT NOT NULL, " +
                    "`itemType` TEXT NOT NULL, `query` TEXT NOT NULL, `rankAtSelection` INTEGER NOT NULL, " +
                    "`visibleItems` TEXT NOT NULL, `timestamp` INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE `transitions` (`previousItem` TEXT NOT NULL, `nextItem` TEXT NOT NULL, " +
                    "`count` INTEGER NOT NULL, PRIMARY KEY(`previousItem`, `nextItem`))",
            )
            db.execSQL(
                "CREATE TABLE `app_aliases` (`packageName` TEXT NOT NULL, `alias` TEXT NOT NULL, " +
                    "PRIMARY KEY(`packageName`, `alias`))",
            )
            db.execSQL(
                "INSERT INTO selection_events (itemId, itemType, query, rankAtSelection, visibleItems, timestamp) VALUES " +
                    "('app:com.whatsapp|UserHandle{0}', 'app', 'whatsapp', 0, '[]', $now), " +
                    "('app:com.whatsapp|UserHandle{0}', 'app', 'wh', 0, '[]', $now), " +
                    "('smart:CALCULATOR', 'smart', '2+2', 0, '[]', $now)",
            )
            db.execSQL(
                "INSERT INTO transitions VALUES ('app:com.slack|UserHandle{0}', 'app:com.whatsapp|UserHandle{0}', 7)",
            )
            db.execSQL("INSERT INTO app_aliases VALUES ('com.whatsapp', 'wa')")
            db.version = 2
        }

        val db = Room.databaseBuilder(context, RankerDatabase::class.java, RankerDatabase.NAME)
            .addMigrations(*RankerDatabase.MIGRATIONS)
            .build()
        val dao = db.usageDao()
        val after = dao.after().single()
        assertEquals("app:com.slack|0" to whatsapp, after.prev to after.next)
        assertEquals(7.0, after.count, 0.0)
        val prefixes = dao.prefixes().associate { it.prefix to it.count }
        assertEquals(setOf("w", "wh", "wha"), prefixes.keys)
        assertEquals(2.0, prefixes.getValue("w"), 0.01)
        assertEquals(1.0, prefixes.getValue("wha"), 0.01)
        assertEquals(listOf("wa"), db.appAliasDao().getAll().map { it.alias })
        db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
            val tables = buildList { while (c.moveToNext()) add(c.getString(0)) }
            assertFalse("selection_events" in tables)
            assertFalse("transitions" in tables)
        }
        db.close()
    }

    @Test
    fun `old open counts carry over and the model's files are deleted`() = runBlocking {
        val weights = File(context.filesDir, "neural_ranker_weights.bin").apply { writeBytes(ByteArray(8)) }
        context.getSharedPreferences("neural_ranker", Context.MODE_PRIVATE).edit().putInt("selection_count", 80).commit()
        context.getSharedPreferences("com.vkpdeveloper.ftw", Context.MODE_PRIVATE).edit()
            .putInt("${Prefs.OPEN_COUNT_PREFIX}com.whatsapp", 50)
            .putInt("${Prefs.OPEN_COUNT_PREFIX}com.slack", 5)
            .putInt("${Prefs.OPEN_COUNT_PREFIX}link:abc", 12)
            .putInt("${Prefs.TIME_BUCKET_PREFIX}2_com.whatsapp", 20)
            .commit()

        val usage = UsageStore.snapshot(context)

        assertTrue(usage.score(whatsapp) > usage.score("app:com.slack|0"))
        assertTrue(usage.score("link:abc") > usage.score("app:com.slack|0"))
        assertFalse(weights.exists())
        assertFalse(File(context.applicationInfo.dataDir, "shared_prefs/neural_ranker.xml").exists())
        assertTrue(Prefs(context).takeLegacyUsageCounters().isEmpty())
    }

    @Test
    fun `old counts are scaled down so new habits catch up`() {
        val rows = UsageStore.legacyRows(mapOf("${Prefs.OPEN_COUNT_PREFIX}a" to 900, "${Prefs.OPEN_COUNT_PREFIX}b" to 300), 0, 1L)
            .associateBy { it.itemId }
        assertEquals(225.0, rows.getValue("app:a|0").opens, 1e-9)
        assertEquals(75.0, rows.getValue("app:b|0").opens, 1e-9)
    }

    @Test
    fun `a search pick keeps three letters, never the typed text`() = runBlocking {
        UsageStore.recordOpen(context, whatsapp, SearchPick("whatsapp web", 0))!!.join()
        UsageStore.recordOpen(context, whatsapp, SearchPick("wh", 2))!!.join()

        val dao = RankerDatabase.getInstance(context).usageDao()
        assertEquals(setOf("w", "wh", "wha"), dao.prefixes().map { it.prefix }.toSet())
        assertEquals(listOf(SearchHits(2, 1, 0), SearchHits(3, 1, 1)), dao.hits())
        UsageStore.closeForTest()
        val files = context.getDatabasePath(RankerDatabase.NAME).parentFile!!.listFiles()!!
        for (file in files) assertFalse(file.name, String(file.readBytes(), Charsets.ISO_8859_1).contains("whatsapp web"))
    }

    @Test
    fun `nothing is learned while the switch is off`() = runBlocking {
        Prefs(context).searchLearns = false
        assertNull(UsageStore.recordOpen(context, whatsapp, SearchPick("wh", 0)))
        assertNull(UsageStore.recordGiveUp(context, "wh"))
        assertTrue(UsageStore.snapshot(context).best(listOf(whatsapp), 1).isEmpty())
        Prefs(context).searchLearns = true
    }

    @Test
    fun `forget clears every count`() = runBlocking {
        UsageStore.recordOpen(context, "app:com.slack|0")!!.join()
        UsageStore.recordOpen(context, whatsapp, SearchPick("wh", 0))!!.join()
        UsageStore.recordGiveUp(context, "sl")!!.join()

        UsageStore.reset(context)

        val dao = RankerDatabase.getInstance(context).usageDao()
        assertTrue(dao.usage().isEmpty() && dao.after().isEmpty() && dao.prefixes().isEmpty() && dao.hits().isEmpty())
        assertTrue(UsageStore.snapshot(context).best(listOf(whatsapp), 1).isEmpty())
    }

    @Test
    fun `the last counts are at hand until they are forgotten, turned off or outdated`() = runBlocking {
        val prefs = Prefs(context)
        fun last() = UsageStore.lastSnapshot(context).best(listOf(whatsapp), 1)
        assertTrue(last().isEmpty())
        UsageStore.recordOpen(context, whatsapp)!!.join()
        UsageStore.snapshot(context)
        assertEquals(listOf(whatsapp), last())

        prefs.searchNeverSuggest = setOf(whatsapp)
        assertTrue(last().isEmpty())
        prefs.searchNeverSuggest = emptySet()

        prefs.searchLearns = false
        assertTrue(last().isEmpty())
        prefs.searchLearns = true

        UsageStore.reset(context)
        assertTrue(last().isEmpty())
    }

    @Test
    fun `backup carries opens and what follows what, not typed letters`() = runBlocking {
        UsageStore.recordOpen(context, "app:com.slack|0")!!.join()
        UsageStore.recordOpen(context, whatsapp, SearchPick("wh", 0))!!.join()
        val text = UsageCodec.export(context)
        assertFalse(text.contains("\"wh\""))

        UsageStore.reset(context)
        UsageCodec.import(context, text)

        val (usage, after) = UsageStore.exportOpens(context)
        assertEquals(setOf("app:com.slack|0", whatsapp), usage.map { it.itemId }.toSet())
        assertEquals("app:com.slack|0" to whatsapp, after.single().let { it.prev to it.next })
    }
}

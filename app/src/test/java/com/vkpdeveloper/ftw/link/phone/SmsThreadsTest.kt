package com.vkpdeveloper.ftw.link.phone

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SmsThreadsTest {
    private lateinit var store: Store

    @Before
    fun openStore() {
        store = Store(SQLiteDatabase.create(null))
        sql(
            "CREATE TABLE sms (_id INTEGER PRIMARY KEY, thread_id INTEGER, address TEXT, body TEXT, date INTEGER, read INTEGER, type INTEGER)",
            "CREATE TABLE pdu (_id INTEGER PRIMARY KEY, thread_id INTEGER, date INTEGER, read INTEGER, msg_box INTEGER, m_type INTEGER)",
            "CREATE TABLE part (_id INTEGER PRIMARY KEY, mid INTEGER, ct TEXT, name TEXT, fn TEXT, cl TEXT, text TEXT, _data TEXT)",
            "CREATE TABLE threads (_id INTEGER PRIMARY KEY, recipient_ids TEXT)",
            "CREATE TABLE canonical (_id INTEGER PRIMARY KEY, address TEXT)",
        )
        listOf("sms", "mms", "mms-sms").forEach { Robolectric.setupContentProvider(Texts::class.java, it).store = store }
    }

    @After
    fun closeStore() = store.db.close()

    @Test
    fun `texts, picture texts and group texts list the same with or without a limit in the query`() {
        sql(
            "INSERT INTO sms VALUES (10, 1, '+911', 'Old news', 1000000, 1, 1)",
            "INSERT INTO sms VALUES (11, 1, '+911', 'Are you here?', 5000000, 0, 1)",
            "INSERT INTO sms VALUES (12, 3, '+933', 'Newest words', 6000000, 1, 2)",
            "INSERT INTO sms VALUES (13, 2, '+922', 'See the photo', 3000000, 0, 1)",
            "INSERT INTO sms VALUES (14, 5, '+955', 'Too old to show', 500000, 0, 1)",
            "INSERT INTO pdu VALUES (1, 2, 7000, 0, 1, 132)",
            "INSERT INTO pdu VALUES (2, 3, 4000, 1, 1, 132)",
            "INSERT INTO pdu VALUES (3, 4, 6500, 1, 1, 132)",
            "INSERT INTO part VALUES (1, 1, 'image/jpeg', NULL, NULL, NULL, NULL, '/photo')",
            "INSERT INTO part VALUES (2, 3, 'text/plain', NULL, NULL, NULL, 'Dinner?', NULL)",
            "INSERT INTO threads VALUES (4, '1 2')",
            "INSERT INTO canonical VALUES (1, '+941')",
            "INSERT INTO canonical VALUES (2, '+942')",
        )
        for (takesLimit in listOf(true, false)) {
            store.reset(takesLimit)
            assertEquals(
                listOf(
                    "2, +922, Photo, 7000000, unread 2, people 1",
                    "4, +941, Dinner?, 6500000, unread 0, people 2",
                    "3, +933, Newest words, 6000000, unread 0, people 1",
                    "1, +911, Are you here?, 5000000, unread 1, people 1",
                ),
                threads(limit = 4),
            )
            assertEquals("one text per thread has its words read", 4, store.wordsRead)
        }
    }

    @Test
    fun `only the newest 5000 texts are looked through`() {
        sql(
            "INSERT INTO sms WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 5001) " +
                "SELECT i, 1, '+911', 'Text ' || i, i, 0, 1 FROM n",
        )
        for (takesLimit in listOf(true, false)) {
            store.reset(takesLimit)
            assertEquals(listOf("1, +911, Text 5001, 5001, unread 5000, people 1"), threads(limit = 60))
            assertEquals(1, store.wordsRead)
            assertEquals(if (takesLimit) 5000 else 5001, store.mostRows)
        }
    }

    @Test
    fun `a page of one thread is the same with or without a limit in the query`() {
        sql(
            "INSERT INTO sms VALUES (10, 1, '+911', 'One', 1000, 1, 1)",
            "INSERT INTO sms VALUES (11, 1, '+911', 'Three', 3000, 1, 1)",
            "INSERT INTO sms VALUES (12, 1, '+911', 'Two', 2000, 1, 2)",
            "INSERT INTO sms VALUES (13, 2, '+922', 'Elsewhere', 2500, 1, 1)",
        )
        for (takesLimit in listOf(true, false)) {
            store.reset(takesLimit)
            assertEquals(listOf("Three", "Two"), bodies(before = 0, limit = 2))
            assertEquals(listOf("Two"), bodies(before = 3000, limit = 1))
        }
    }

    private fun sql(vararg statements: String) = statements.forEach { store.db.execSQL(it) }

    private fun threads(limit: Int): List<String> {
        val list = SmsStore.threads(RuntimeEnvironment.getApplication(), limit).getJSONArray("threads")
        return (0 until list.length()).map { list.getJSONObject(it) }.map {
            val people = it.optJSONArray("addresses")?.length() ?: 1
            "${it.getLong("threadId")}, ${it.getString("address")}, ${it.getString("snippet")}, ${it.getLong("time")}, " +
                "unread ${it.getInt("unread")}, people $people"
        }
    }

    private fun bodies(before: Long, limit: Int): List<String> {
        val page = SmsStore.messages(RuntimeEnvironment.getApplication(), 1, before, limit).getJSONArray("messages")
        return (0 until page.length()).map { page.getJSONObject(it).getString("body") }
    }

    class Store(val db: SQLiteDatabase) {
        var takesLimit = true
        var wordsRead = 0
        var mostRows = 0

        fun reset(takesLimit: Boolean) {
            this.takesLimit = takesLimit
            wordsRead = 0
            mostRows = 0
        }
    }

    /** Android's texts store, with real SQL behind it. */
    class Texts : ContentProvider() {
        lateinit var store: Store

        override fun onCreate() = true

        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
            require(store.takesLimit || order?.contains("LIMIT") != true) { "Invalid token LIMIT" }
            val table = when {
                uri.authority == "sms" -> "sms"
                uri.path == "/part" -> "part"
                uri.authority == "mms" -> "pdu"
                uri.path == "/conversations" -> "threads"
                else -> "canonical"
            }
            val cursor = store.db.query(table, projection, selection, args, null, null, order)
            store.mostRows = maxOf(store.mostRows, cursor.count)
            if (projection?.contains("body") == true) store.wordsRead += cursor.count
            return cursor
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }
}

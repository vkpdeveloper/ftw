package com.vkpdeveloper.ftw.link

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Android 9 takes the limit in the sort order, Android 15 as an argument. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28, 35])
class LinkFilesRecentTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        Robolectric.setupContentProvider(MediaTables::class.java, MediaStore.AUTHORITY)
        MediaTables.photos = emptyList()
        MediaTables.videos = emptyList()
        MediaTables.asked.clear()
        shadowOf(context).grantPermissions(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
        )
        Prefs(context).companionPhotos = true
    }

    private fun row(id: Long, folder: String = "DCIM/Camera") = mapOf(
        MediaStore.MediaColumns._ID to id,
        MediaStore.MediaColumns.DATE_ADDED to id * 100,
        MediaStore.MediaColumns.DATA to "/storage/emulated/0/$folder/$id",
    )

    private fun recording(id: Long) = row(id, "Movies/CalmOS")

    private fun recent(limit: Int): List<String> {
        val page = LinkFiles.recent(context, limit, before = null, videos = true).getJSONArray("photos")
        return (0 until page.length()).map { page.getJSONObject(it).getString("id") }
    }

    private fun asked(table: String) = MediaTables.asked.filter { it.first == table }.map { it.second }

    @Test
    fun `a page of photos asks for that many rows, once`() {
        MediaTables.photos = (10L downTo 1L).map { row(it) }

        assertEquals(listOf("10", "9", "8"), recent(limit = 3))
        assertEquals(listOf(0 to 3), asked("images"))
    }

    @Test
    fun `videos left out do not shorten the page`() {
        MediaTables.videos = (10L downTo 1L).map { if (it in listOf(10L, 9L, 8L, 6L)) recording(it) else row(it) }

        assertEquals(listOf("video:7", "video:5", "video:4"), recent(limit = 3))
        assertEquals(listOf(0 to 3, 3 to 3, 6 to 3), asked("video"))
    }

    @Test
    fun `the end of the table ends a short page`() {
        MediaTables.videos = listOf(row(4), recording(3), recording(2), row(1))

        assertEquals(listOf("video:4", "video:1"), recent(limit = 3))
        assertEquals(listOf(0 to 3, 3 to 3), asked("video"))
    }

    class MediaTables : ContentProvider() {
        override fun onCreate() = true

        override fun query(uri: Uri, projection: Array<String>?, queryArgs: Bundle?, signal: CancellationSignal?): Cursor {
            val args = requireNotNull(queryArgs)
            return batch(uri, projection, args.getInt(ContentResolver.QUERY_ARG_OFFSET), args.getInt(ContentResolver.QUERY_ARG_LIMIT))
        }

        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
            val (skip, limit) = requireNotNull(order).substringAfter(" LIMIT ").split(", ").map { it.toInt() }
            return batch(uri, projection, skip, limit)
        }

        private fun batch(uri: Uri, projection: Array<String>?, skip: Int, limit: Int): Cursor {
            val columns = requireNotNull(projection)
            val table = uri.pathSegments[1]
            asked += table to (skip to limit)
            val rows = if (table == "video") videos else photos
            return MatrixCursor(columns).apply {
                rows.drop(skip).take(limit).forEach { row -> addRow(columns.map { row[it] }) }
            }
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

        companion object {
            var photos = emptyList<Map<String, Any>>()
            var videos = emptyList<Map<String, Any>>()
            val asked = mutableListOf<Pair<String, Pair<Int, Int>>>()
        }
    }
}

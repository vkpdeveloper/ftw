package com.vkpdeveloper.ftw.backup

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.backup.archive.SafTreeCodec
import com.vkpdeveloper.ftw.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val AUTHORITY = "com.example.files"
private const val TOO_BIG = 9L * 1024 * 1024

/** Backing up a folder the user picked. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SafTreeCodecTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val context = object : ContextWrapper(app) {
        override fun checkCallingOrSelfUriPermission(uri: Uri, modeFlags: Int) = PackageManager.PERMISSION_GRANTED
    }
    private val tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root")
    private val provider = Robolectric.setupContentProvider(PickedFolder::class.java, AUTHORITY)

    @Before
    fun pickFolder() {
        Prefs(app).moneyLogDirectoryUri = tree.toString()
        provider.rows += PickedFolder.Row(parent = null, id = "root", type = Document.MIME_TYPE_DIR)
    }

    @Test
    fun `each folder is asked once, however many files it holds`() {
        file("root", "config.json")
        folder("root", "finance")
        repeat(20) { file("finance", "week-$it.json") }
        file("finance", "photo.png")

        val entries = SafTreeCodec.export(context)

        val weeks = List(20) { "finance/week-$it.json" }
        assertEquals((weeks + "config.json").sorted(), entries.map { it.relativePath })
        assertEquals("week-7.json", String(entries.first { it.relativePath == "finance/week-7.json" }.bytes))
        assertEquals(listOf(children("root"), children("finance")), provider.asked.filter { it != document("root") })
    }

    @Test
    fun `a file over the limit is left out, also when only the file itself tells its size`() {
        file("root", "small.json", listedSize = 10)
        file("root", "big.json", listedSize = TOO_BIG)
        file("root", "small-unlisted.json", listedSize = null, size = 10)
        file("root", "big-unlisted.json", listedSize = null, size = TOO_BIG)

        assertEquals(listOf("small-unlisted.json", "small.json"), SafTreeCodec.export(context).map { it.relativePath })
    }

    private fun folder(parent: String, id: String) {
        provider.rows += PickedFolder.Row(parent, id, Document.MIME_TYPE_DIR)
    }

    /** A file whose id, name and words are all [id]. */
    private fun file(parent: String, id: String, listedSize: Long? = 10, size: Long? = listedSize) {
        provider.rows += PickedFolder.Row(parent, id, "application/octet-stream", listedSize, size)
        shadowOf(app.contentResolver).registerInputStream(document(id), id.byteInputStream())
    }

    private fun document(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun children(id: String) = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)

    internal class PickedFolder : ContentProvider() {
        class Row(
            val parent: String?,
            val id: String,
            val type: String,
            val listedSize: Long? = null,
            val size: Long? = null,
        )

        val rows = mutableListOf<Row>()
        val asked = mutableListOf<Uri>()

        override fun onCreate() = true

        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
            asked += uri
            val id = DocumentsContract.getDocumentId(uri)
            val listing = uri.lastPathSegment == "children"
            val columns = requireNotNull(projection)
            return MatrixCursor(columns).apply {
                rows.filter { (if (listing) it.parent else it.id) == id }.forEach { row ->
                    addRow(columns.map { value(row, it, listing) })
                }
            }
        }

        private fun value(row: Row, column: String, listing: Boolean): Any? = when (column) {
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME -> row.id
            Document.COLUMN_MIME_TYPE -> row.type
            Document.COLUMN_FLAGS -> Document.FLAG_DIR_SUPPORTS_CREATE
            Document.COLUMN_SIZE -> if (listing) row.listedSize else row.size
            else -> null
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }
}

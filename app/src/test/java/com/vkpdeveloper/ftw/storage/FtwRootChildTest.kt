package com.vkpdeveloper.ftw.storage

import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.IntentFilter
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.documentfile.provider.DocumentFile
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val AUTHORITY = "com.example.files"

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FtwRootChildTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root")
    private val provider = Robolectric.setupContentProvider(PickedFolder::class.java, AUTHORITY)

    @Test
    fun `a file in a picked folder is found in one query, in a folder inside it too`() {
        showProvider()
        provider.add("root", "1", "finance")
        repeat(50) { provider.add("1", "week-$it", "$it.json") }

        val finance = FtwRoot.child(context, pickedFolder(), "finance")!!
        assertEquals(document("1"), finance.uri)
        provider.queries = 0

        assertEquals(document("week-49"), FtwRoot.child(context, finance, "49.json")?.uri)
        assertEquals(1, provider.queries)
        assertNull(FtwRoot.child(context, finance, "finance"))
    }

    @Test
    fun `the first of two files with one name wins`() {
        showProvider()
        provider.add("root", "1", "config.json")
        provider.add("root", "2", "config.json")

        assertEquals(document("1"), FtwRoot.child(context, pickedFolder(), "config.json")?.uri)
    }

    @Test
    fun `a folder that cannot be read has no children`() {
        showProvider()
        provider.add("root", "1", "config.json")
        provider.broken = true

        assertNull(FtwRoot.child(context, pickedFolder(), "config.json"))
    }

    @Test
    fun `a hidden provider still gives the file, never the picked folder itself`() {
        provider.add("root", "1", "config.json")

        assertEquals(document("1"), FtwRoot.child(context, pickedFolder(), "config.json")?.uri)
    }

    @Test
    fun `a name cannot lead out of a folder on the phone`() {
        val config = temp.newFile("config.json")
        val root = DocumentFile.fromFile(temp.root)
        val ai = DocumentFile.fromFile(temp.newFolder("ai"))

        assertEquals(Uri.fromFile(config), FtwRoot.child(context, root, "config.json")?.uri)
        assertNull(FtwRoot.child(context, ai, "config.json"))
        assertNull(FtwRoot.child(context, ai, "../config.json"))
    }

    private fun pickedFolder() = DocumentFile.fromTreeUri(context, tree)!!

    private fun document(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    /** DocumentFile asks the package manager whether an address belongs to a files app. */
    private fun showProvider() {
        val info = ProviderInfo().apply {
            packageName = "com.example.files"
            name = PickedFolder::class.java.name
            authority = AUTHORITY
        }
        shadowOf(context.packageManager).apply {
            addOrUpdateProvider(info)
            addIntentFilterForProvider(
                ComponentName(info.packageName, info.name),
                IntentFilter(DocumentsContract.PROVIDER_INTERFACE),
            )
        }
    }

    internal class PickedFolder : ContentProvider() {
        private val documents = mutableListOf<Map<String, String>>()
        var queries = 0
        var broken = false

        fun add(parent: String, id: String, name: String) {
            documents += mapOf("parent" to parent, Document.COLUMN_DOCUMENT_ID to id, Document.COLUMN_DISPLAY_NAME to name)
        }

        override fun onCreate() = true

        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
            queries++
            check(!broken) { "The folder is gone" }
            val id = DocumentsContract.getDocumentId(uri)
            val key = if (uri.lastPathSegment == "children") "parent" else Document.COLUMN_DOCUMENT_ID
            val columns = requireNotNull(projection)
            return MatrixCursor(columns).apply {
                documents.filter { it[key] == id }.forEach { row -> addRow(columns.map { row[it] }) }
            }
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }
}

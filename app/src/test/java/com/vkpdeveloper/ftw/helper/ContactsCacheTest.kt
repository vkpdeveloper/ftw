package com.vkpdeveloper.ftw.helper

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ContactsCacheTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        ContactsHelper.clearCache()
        // A test before this one may have left it watching that test's app.
        ReflectionHelpers.setStaticField(ContactsHelper::class.java, "observer", null)
        Robolectric.setupContentProvider(Contacts::class.java, ContactsContract.AUTHORITY)
        shadowOf(context).grantPermissions(Manifest.permission.READ_CONTACTS)
    }

    @After
    fun clear() = ContactsHelper.clearCache()

    private suspend fun names() = ContactsHelper.indexedContacts(context).map { it.contact.name }

    @Test
    fun `contacts are read and indexed once, until they change`() = runBlocking {
        Contacts.names = listOf("Mom", "Ravi")
        val (first, second) = List(2) { async(Dispatchers.Default) { ContactsHelper.indexedContacts(context) } }.awaitAll()
        assertSame(first, second)
        assertSame(first, ContactsHelper.indexedContacts(context))
        assertEquals(listOf("Mom", "Ravi"), names())
        assertEquals(1, Contacts.reads)

        Contacts.names += "Tom"
        context.contentResolver.notifyChange(ContactsContract.AUTHORITY_URI, null)
        // Zoe is added when this read already has its rows.
        Contacts.afterRead = {
            Contacts.afterRead = {}
            Contacts.names += "Zoe"
            context.contentResolver.notifyChange(ContactsContract.AUTHORITY_URI, null)
        }
        assertEquals(listOf("Mom", "Ravi", "Tom"), names())
        assertEquals(listOf("Mom", "Ravi", "Tom", "Zoe"), names())
        assertEquals(3, Contacts.reads)
    }

    class Contacts : ContentProvider() {
        override fun onCreate() = true

        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
            val columns = requireNotNull(projection)
            val rows = names.mapIndexed { i, name ->
                mapOf(Phone.CONTACT_ID to i, Phone.DISPLAY_NAME to name, Phone.NUMBER to "98450 1234$i", Phone.TYPE to Phone.TYPE_MOBILE)
            }
            val cursor = MatrixCursor(columns).apply { rows.forEach { row -> addRow(columns.map { row[it] }) } }
            reads++
            afterRead()
            return cursor
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

        companion object {
            @Volatile var names = emptyList<String>()
            @Volatile var reads = 0
            @Volatile var afterRead: () -> Unit = {}
        }
    }
}

package com.vkpdeveloper.ftw.helper

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.data.SearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object ContactsHelper {
    private var cachedContacts: List<SearchResult.Contact>? = null
    private val nonDialableRegex = Regex("[^0-9+]")

    suspend fun searchContacts(context: Context, query: String): List<SearchResult.Contact> {
        return withContext(Dispatchers.IO) {
            val contacts = getAllContacts(context)
            if (query.isBlank()) {
                contacts.take(10)
            } else {
                contacts.filter { contact ->
                    contact.name.contains(query, ignoreCase = true)
                }
            }
        }
    }

    suspend fun getAllContacts(context: Context): List<SearchResult.Contact> {
        cachedContacts?.takeIf { it.isNotEmpty() }?.let { return it }

        // Don't read (or cache) anything until permission is actually granted —
        // otherwise an early call caches an empty list that never refreshes.
        if (ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_CONTACTS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }

        return withContext(Dispatchers.IO) {
            val contacts = mutableListOf<SearchResult.Contact>()
            val contentResolver: ContentResolver = context.contentResolver

            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.PHOTO_URI,
                ContactsContract.CommonDataKinds.Phone.TYPE,
                ContactsContract.CommonDataKinds.Phone.LABEL,
            )

            val selection = "${ContactsContract.CommonDataKinds.Phone.NUMBER} IS NOT NULL AND ${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} IS NOT NULL"
            val sortOrder = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"

            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                null,
                sortOrder
            )?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val photoUriIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_URI)
                val typeIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
                val labelIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)

                val seenNumbers = mutableSetOf<String>()

                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIndex) ?: continue
                    val number = cursor.getString(numberIndex) ?: continue
                    val photoUri = cursor.getString(photoUriIndex)

                    val normalizedNumber = number.replace(nonDialableRegex, "")
                    if (normalizedNumber in seenNumbers) continue
                    seenNumbers.add(normalizedNumber)

                    contacts.add(
                        SearchResult.Contact(
                            name = name,
                            phoneNumber = number,
                            photoUri = photoUri,
                            phoneType = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                                context.resources,
                                cursor.getInt(typeIndex),
                                cursor.getString(labelIndex),
                            ).toString().lowercase(),
                        )
                    )
                }
            }

            if (contacts.isNotEmpty()) cachedContacts = contacts
            contacts
        }
    }

    fun clearCache() {
        cachedContacts = null
    }
}

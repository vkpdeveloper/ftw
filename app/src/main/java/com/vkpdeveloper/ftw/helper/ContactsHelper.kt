package com.vkpdeveloper.ftw.helper

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.data.SearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One number of a [Person]. [type] is "mobile", "work" and so on in English, as the assistant says it, or the person's own label. */
data class PhoneLine(
    val number: String,
    val type: String,
    val mobile: Boolean = false,
    /** Set as the default number in the contacts app. */
    val default: Boolean = false,
    /** The number with its country code, as Android works it out: "+919876543210". Null when it can't. */
    val full: String? = null,
) {
    val lastDigits get() = number.filter(Char::isDigit).takeLast(4)

    /** The same number written two ways: "+91 98765 43210" and "098765 43210". */
    fun sameAs(other: PhoneLine): Boolean {
        // The assistant can't dial one, so it must not hide the plain number. Android's full number leaves it out.
        if (extension != other.extension) return false
        if (full != null && other.full != null) return full == other.full
        val a = plain()
        val b = other.plain()
        if (a == b) return true
        // Written the same way, a digit apart is someone else: +1 202... and +1 302...
        val withCountry = a.startsWith('+')
        if (withCountry == b.startsWith('+') && (withCountry || a.length == b.length)) return false
        // Without its country code or leading 0, one is how the other ends.
        val (short, long) = listOf(a, b).map { it.trimStart('+', '0') }.sortedBy { it.length }
        return short.length >= LOCAL_DIGITS && long.endsWith(short)
    }

    /** What follows the number, as it is written: "ext. 12" or ",12#". */
    private val extension get() = number.dropWhile { !it.isLetter() && it !in ",;#*" }

    /** Only the digits, and "+" when the country code is there: "0091 98765" is "+9198765". */
    private fun plain(): String {
        val kept = number.filter { it.isDigit() || it == '+' }
        return if (kept.startsWith("00")) "+" + kept.drop(2) else kept
    }

    private companion object {
        /** Shorter ones are service numbers, which other numbers may end in: "1800" and "91800". */
        const val LOCAL_DIGITS = 9
    }
}

/** Someone in the contacts, with every number they have, each once. */
data class Person(
    val name: String,
    val lines: List<PhoneLine>,
    val starred: Boolean = false,
) {
    /** The number meant when nobody says which: the default, the only one, or the only mobile. Null: ask. */
    val likelyLine: PhoneLine?
        get() = when {
            lines.size == 1 -> lines.single()
            else -> lines.singleOrNull { it.default } ?: lines.singleOrNull { it.mobile }
        }
}

/** A contact with its name and number normalized once, not per drawer or keystroke. */
class IndexedContact(val contact: SearchResult.Contact) {
    val name = SearchMatcher.Prepared(contact.name)
    val phoneDigits = dialableChars(contact.phoneNumber)

    init {
        // Worked out on first use without a lock, and searches on several threads share this.
        name.raw
        name.partsAcronym
    }
}

internal fun dialableChars(value: String): String = value.filter { it.isDigit() || it == '+' }

object ContactsHelper {
    /** A phone number row as Android lists it: one per number, not per person. */
    internal data class PhoneRow(val contactId: Long, val name: String, val line: PhoneLine, val starred: Boolean = false)

    /** One read of the contacts. The index is made when search first asks: the assistant needs only the names, and soon. */
    private class Cached(val contacts: List<SearchResult.Contact>) {
        val index = lazy { contacts.map(::IndexedContact) }
    }

    @Volatile private var cached: Cached? = null

    /** Goes up with every [clearCache], so a read that began before a change isn't kept. */
    @Volatile private var clears = 0
    private val readLock = Mutex()
    private var observer: ContentObserver? = null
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

    suspend fun getAllContacts(context: Context): List<SearchResult.Contact> = load(context)?.contacts.orEmpty()

    /** [getAllContacts] ready to search. Once made it returns without suspending, so the drawer has them before its first frame. */
    suspend fun indexedContacts(context: Context): List<IndexedContact> {
        cached?.index?.takeIf { it.isInitialized() }?.let { return it.value }
        val loaded = load(context) ?: return emptyList()
        return withContext(Dispatchers.Default) { loaded.index.value }
    }

    private suspend fun load(context: Context): Cached? {
        cached?.let { return it }

        // Don't read (or cache) anything until permission is actually granted —
        // otherwise an early call caches an empty list that never refreshes.
        if (ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_CONTACTS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }

        // The drawer can ask twice while it opens; the second waits for the first read.
        return withContext(Dispatchers.IO) {
            readLock.withLock { cached ?: read(context) }
        }
    }

    private fun read(context: Context): Cached {
        watch(context)
        val clearsBefore = clears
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

        val loaded = Cached(contacts)
        synchronized(this) {
            if (contacts.isNotEmpty() && clears == clearsBefore) cached = loaded
        }
        return loaded
    }

    /** Any change to the contacts makes the next search read them again. Runs under [readLock]. */
    private fun watch(context: Context) {
        if (observer != null) return
        val watcher = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) = clearCache()
        }
        runCatching {
            context.applicationContext.contentResolver
                .registerContentObserver(ContactsContract.AUTHORITY_URI, true, watcher)
        }.onSuccess { observer = watcher }
    }

    /** Everyone with a number, read fresh: a call must never use a number that was changed or deleted. */
    suspend fun people(context: Context): List<Person> = withContext(Dispatchers.IO) {
        clearCache()
        val phone = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL,
            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.STARRED,
            ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
        )
        val rows = mutableListOf<PhoneRow>()
        context.contentResolver.query(phone, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1)?.trim().orEmpty()
                val number = cursor.getString(2)?.trim().orEmpty()
                if (name.isEmpty() || number.isEmpty()) continue
                val label = cursor.getString(4)?.trim().orEmpty()
                // A custom type without a name would be read out as "custom".
                val type = cursor.getInt(3).takeUnless { it == ContactsContract.CommonDataKinds.Phone.TYPE_CUSTOM && label.isEmpty() }
                    ?: ContactsContract.CommonDataKinds.Phone.TYPE_OTHER
                rows += PhoneRow(
                    contactId = cursor.getLong(0),
                    name = name,
                    line = PhoneLine(
                        number = number,
                        // Android's own labels come in the phone's language, where "work" isn't found.
                        type = when (type) {
                            ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE -> "mobile"
                            ContactsContract.CommonDataKinds.Phone.TYPE_WORK -> "work"
                            ContactsContract.CommonDataKinds.Phone.TYPE_HOME -> "home"
                            ContactsContract.CommonDataKinds.Phone.TYPE_OTHER -> "other"
                            else -> ContactsContract.CommonDataKinds.Phone
                                .getTypeLabel(context.resources, type, label).toString().lowercase()
                        },
                        mobile = type == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE ||
                            type == ContactsContract.CommonDataKinds.Phone.TYPE_WORK_MOBILE,
                        default = cursor.getInt(5) != 0,
                        full = cursor.getString(7),
                    ),
                    starred = cursor.getInt(6) != 0,
                )
            }
        }
        group(rows)
    }

    /**
     * Rows to people: a contact's numbers together, and copies of one contact
     * (SIM and account) as one. Copies share a name and a number; the same name
     * with other numbers can be somebody else.
     */
    internal fun group(rows: List<PhoneRow>): List<Person> =
        rows.groupBy { it.contactId }.values
            .map { own -> Person(own.first().name, distinct(own.map { it.line }), own.any { it.starred }) }
            .groupBy { person -> person.name.lowercase().replace(notInNames, "").ifEmpty { person.name } }.values
            .flatMap { named ->
                named.fold(emptyList<Person>()) { kept, person ->
                    val (copies, others) = kept.partition { it.lines.any { line -> person.lines.any(line::sameAs) } }
                    val all = copies + person
                    others + all.maxBy { it.lines.size }.copy(lines = distinct(all.flatMap { it.lines }), starred = all.any { it.starred })
                }
            }

    /** A SIM card keeps "Mom ❤️" as "Mom". */
    private val notInNames = Regex("[^\\p{L}\\p{M}\\p{N}]+|[\\u20D0-\\u20FF\\uFE00-\\uFE0F]+")

    private fun distinct(lines: List<PhoneLine>): List<PhoneLine> =
        lines.fold(emptyList()) { kept, line ->
            val at = kept.indexOfFirst { it.sameAs(line) }
            when {
                at < 0 -> kept + line
                line.default && !kept[at].default -> kept.toMutableList().apply { set(at, line) }
                else -> kept
            }
        }

    @Synchronized
    fun clearCache() {
        clears++
        cached = null
    }
}

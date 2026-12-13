package com.vkpdeveloper.ftw.link

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * `contacts`: every contact with a phone number, for the computer's bar to
 * search on its own ("call mom"), next to `contacts.search` under Calls and
 * contacts. The list carries a revision; a computer that sends the one it
 * holds gets `unchanged` back instead of the list. While a computer is
 * connected the phone watches the contacts and sends `contacts.changed`
 * with the new revision, a few seconds after they settle.
 *
 * Needs READ_CONTACTS, which both builds already ask for. Photos are left out.
 */
object LinkContacts {
    const val FEATURE = "contacts"

    /** More than anyone keeps; the list stays one message. */
    const val MAX = 10_000

    private const val OFF = "Contacts are off for CalmOS. Allow Contacts in the phone's Settings > Apps > CalmOS > Permissions."
    private const val DEBOUNCE_MS = 3_000L

    fun granted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** One phone number row of a contact, as Android lists them. */
    data class Row(val id: Long, val name: String?, val number: String?, val starred: Boolean, val times: Int, val last: Long)

    data class Entry(
        val id: Long,
        val name: String,
        val numbers: List<String>,
        val starred: Boolean,
        val timesContacted: Int,
        val lastContacted: Long,
    ) {
        fun json(): JSONObject = JSONObject()
            .put("id", id.toString())
            .put("name", name)
            .put("numbers", JSONArray(numbers))
            .put("starred", starred)
            .apply {
                if (timesContacted > 0) put("timesContacted", timesContacted)
                if (lastContacted > 0) put("lastContacted", lastContacted)
            }
    }

    /**
     * Rows to contacts: one per contact, its numbers in the order Android gave
     * them without repeats (the same digits written two ways count once), a
     * contact with no number left out, sorted by name. At most [max].
     */
    fun group(rows: Sequence<Row>, max: Int = MAX): List<Entry> {
        val byId = LinkedHashMap<Long, Entry>()
        rows.forEach { row ->
            val number = row.number?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
            val digits = number.filter(Char::isDigit)
            val known = byId[row.id]
            if (known == null) {
                if (byId.size >= max) return@forEach
                val name = row.name?.trim()?.takeIf { it.isNotEmpty() } ?: number
                byId[row.id] = Entry(row.id, name, listOf(number), row.starred, row.times, row.last)
            } else if (known.numbers.none { it.filter(Char::isDigit) == digits }) {
                byId[row.id] = known.copy(numbers = known.numbers + number)
            }
        }
        return byId.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Entry::name).thenBy(Entry::id))
    }

    /**
     * The contacts' revision from each contact's id and when it last changed:
     * the same set of contacts, each unchanged, gives the same revision in any
     * order; one added, removed or edited gives another.
     */
    fun revision(contacts: Sequence<Pair<Long, Long>>): String {
        var count = 0
        var newest = 0L
        var mix = 0L
        contacts.forEach { (id, updated) ->
            count++
            newest = maxOf(newest, updated)
            mix += spread(id * 31 + updated)
        }
        return "1-$count-$newest-${java.lang.Long.toHexString(mix)}"
    }

    /** A 64-bit mix (splitmix64's finalizer), so summing ids keeps their differences. */
    private fun spread(value: Long): Long {
        var z = value + -0x61c8864680b583ebL
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }

    /** The `contacts.list` reply: the list, or `unchanged` when [known] is the revision now. */
    fun list(context: Context, known: String?): JSONObject {
        if (!granted(context)) throw LinkError.denied(OFF)
        val rev = revision(context)
        if (known != null && known == rev) return JSONObject().put("rev", rev).put("unchanged", true)
        val entries = group(read(context), MAX + 1)
        val contacts = JSONArray()
        entries.take(MAX).forEach { contacts.put(it.json()) }
        return JSONObject().put("rev", rev).put("contacts", contacts).apply { if (entries.size > MAX) put("truncated", true) }
    }

    /** The revision now, from Android's contacts list. */
    fun revision(context: Context): String {
        val rows = ArrayList<Pair<Long, Long>>()
        context.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP),
            "${ContactsContract.Contacts.HAS_PHONE_NUMBER} = 1",
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) rows += cursor.getLong(0) to cursor.getLong(1)
        }
        return revision(rows.asSequence())
    }

    @Suppress("DEPRECATION")
    private fun read(context: Context): Sequence<Row> {
        val phone = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.Contacts.STARRED,
            // Android 10 and newer keep these at 0, which the list leaves out.
            ContactsContract.Contacts.TIMES_CONTACTED,
            ContactsContract.Contacts.LAST_TIME_CONTACTED,
        )
        val rows = ArrayList<Row>()
        context.contentResolver.query(phone, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                rows += Row(
                    id = cursor.getLong(0),
                    name = cursor.getString(1),
                    number = cursor.getString(2),
                    starred = cursor.getInt(3) != 0,
                    times = cursor.getInt(4),
                    last = cursor.getLong(5),
                )
            }
        }
        return rows.asSequence()
    }

    // ── contacts.changed ─────────────────────────────────────────────────────

    private var observer: ContentObserver? = null
    private var pending: Job? = null
    @Volatile private var sentRev: String? = null

    /** Watches the contacts while a computer is connected; does nothing without READ_CONTACTS. */
    @Synchronized
    fun start(context: Context) {
        if (observer != null || !granted(context)) return
        val app = context.applicationContext
        val watcher = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = changed(app)
        }
        runCatching { app.contentResolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true, watcher) }
            .onSuccess {
                observer = watcher
                Link.scope.launch { sentRev = runCatching { revision(app) }.getOrNull() }
            }
    }

    @Synchronized
    fun stop(context: Context) {
        observer?.let { context.applicationContext.contentResolver.unregisterContentObserver(it) }
        observer = null
        pending?.cancel()
        pending = null
        sentRev = null
    }

    /** Android tells of every small change, a call's "times contacted" too; only a new revision goes out. */
    @Synchronized
    private fun changed(app: Context) {
        if (observer == null) return
        pending?.cancel()
        pending = Link.scope.launch {
            delay(DEBOUNCE_MS)
            if (!granted(app)) return@launch
            val rev = runCatching { revision(app) }.getOrNull() ?: return@launch
            if (rev == sentRev) return@launch
            sentRev = rev
            Link.broadcast(JSONObject().put("t", "contacts.changed").put("rev", rev))
        }
    }
}

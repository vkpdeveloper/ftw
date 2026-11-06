package com.vkpdeveloper.ftw.homeline

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap

/** The parts of a notification the order and missed-call lines read. */
data class LiveNote(
    val key: String,
    val packageName: String,
    val title: String,
    val text: String,
    val postTime: Long,
    val ongoing: Boolean,
    val category: String?,
)

/**
 * Order, ride, trip and missed-call notifications that are showing right now,
 * kept in memory from FTW's notification listener. Nothing is saved: when the
 * notification goes, so does the line.
 */
object LiveNotes {
    private val notes = ConcurrentHashMap<String, LiveNote>()

    fun onConnected(active: Array<StatusBarNotification>?) {
        notes.clear()
        active?.forEach(::onPosted)
    }

    fun onPosted(sbn: StatusBarNotification) {
        val note = from(sbn)
        if (LiveRules.isLive(note) || LiveRules.isMissedCall(note)) notes[note.key] = note else notes.remove(note.key)
    }

    fun onRemoved(sbn: StatusBarNotification) {
        notes.remove(sbn.key)
    }

    fun all(): List<LiveNote> = notes.values.toList()

    private fun from(sbn: StatusBarNotification): LiveNote {
        val extras = sbn.notification.extras
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT)
        return LiveNote(
            key = sbn.key,
            packageName = sbn.packageName,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim(),
            text = text?.toString().orEmpty().trim(),
            postTime = sbn.postTime,
            ongoing = sbn.isOngoing,
            category = sbn.notification.category,
        )
    }
}

object LiveRules {
    private const val HOUR = 3_600_000L

    /** Delivery, ride and travel apps, by package, with the name the line uses. */
    val APPS = mapOf(
        "in.swiggy.android" to "Swiggy",
        "com.application.zomato" to "Zomato",
        "com.grofers.customerapp" to "Blinkit",
        "com.zeptoconsumerapp" to "Zepto",
        "com.bigbasket.mobileapp" to "BigBasket",
        "in.amazon.mShop.android.shopping" to "Amazon",
        "com.amazon.mShop.android.shopping" to "Amazon",
        "com.flipkart.android" to "Flipkart",
        "com.ubercab" to "Uber",
        "com.ubercab.eats" to "Uber Eats",
        "com.olacabs.customer" to "Ola",
        "com.rapido.passenger" to "Rapido",
        "me.lyft.android" to "Lyft",
        "com.dd.doordash" to "DoorDash",
        "com.instacart.client" to "Instacart",
        "in.goindigo.android" to "IndiGo",
        "com.makemytrip" to "MakeMyTrip",
        "com.ixigo.train.ixitrain" to "ixigo",
        "cris.org.in.prs.ima" to "IRCTC",
    )

    private val LIVE_WORDS = Regex(
        """\b(on the way|on its way|out for delivery|arriving|arrives|arrival|picked up|preparing|driver|captain|is here|mins? away|eta|boarding|gate|departs|departure|delayed|pnr|platform)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DONE_WORDS = Regex(
        """\b(delivered|trip ended|ride ended|enjoy your meal|rate your|how was your|order cancelled|ride cancelled)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DIALERS = setOf(
        "com.google.android.dialer",
        "com.android.dialer",
        "com.samsung.android.dialer",
        "com.android.server.telecom",
        "com.oneplus.dialer",
        "com.android.incallui",
    )
    private val MISSED = Regex("""missed (voice |video )?call""", RegexOption.IGNORE_CASE)
    private val PHONE = Regex("""^\+?[\d\s()-]{6,}$""")

    fun isLive(note: LiveNote): Boolean {
        val all = "${note.title} ${note.text}"
        if (DONE_WORDS.containsMatchIn(all)) return false
        return note.packageName in APPS && (note.ongoing || LIVE_WORDS.containsMatchIn(all))
    }

    fun isMissedCall(note: LiveNote): Boolean =
        note.category == Notification.CATEGORY_MISSED_CALL ||
            (note.packageName in DIALERS && MISSED.containsMatchIn(note.title))

    fun orderItem(note: LiveNote): HomeLineItem {
        val app = APPS[note.packageName] ?: note.packageName
        val words = listOf(note.title, note.text).filter { it.isNotBlank() }.distinct().joinToString(", ")
        return HomeLineItem(
            id = "order:${note.key}",
            kind = HomeLineKind.ORDER,
            text = "$app: $words",
            priority = 65,
            expiresAt = note.postTime + 3 * HOUR,
            tap = HomeLineTap.App(note.packageName),
        )
    }

    /** Who called, from the notification: the title or text that isn't "Missed call". */
    fun caller(note: LiveNote): String {
        val fromTitle = MISSED.replace(note.title, "").replace(Regex("""^\s*(from)?\s*[:,-]?\s*""", RegexOption.IGNORE_CASE), "").trim()
        return fromTitle.ifBlank { note.text.lineSequence().firstOrNull()?.trim().orEmpty() }.ifBlank { "Unknown" }
    }

    fun number(who: String): String? = who.takeIf { PHONE.matches(it) }?.filter { it.isDigit() || it == '+' }

    fun callItem(note: LiveNote, number: String?, reply: String): HomeLineItem {
        val who = caller(note)
        return HomeLineItem(
            id = "call:${note.key}:${note.postTime}",
            kind = HomeLineKind.CALL,
            text = "Missed call from $who, ${EventRules.clock(note.postTime)}",
            priority = 50,
            expiresAt = note.postTime + 12 * HOUR,
            tap = number?.let { HomeLineTap.Uri("tel:$it") } ?: HomeLineTap.App(note.packageName),
            more = listOfNotNull(number?.let { HomeLineAction("Text: $reply", HomeLineTap.Message(it, reply)) }),
        )
    }

    /** "In a meeting, will call after 3 pm" while an event runs, else a plain call-back. */
    fun reply(busyUntil: Long?): String =
        if (busyUntil != null) "In a meeting, will call after ${EventRules.clock(busyUntil)}." else "Can't talk now, will call you back soon."
}

object OrderLine : KindSource {
    override val kind = HomeLineKind.ORDER

    override suspend fun items(context: Context, now: Long): List<HomeLineItem> =
        LiveNotes.all().filter(LiveRules::isLive).map(LiveRules::orderItem)
}

object CallLine : KindSource {
    override val kind = HomeLineKind.CALL

    override suspend fun items(context: Context, now: Long): List<HomeLineItem> {
        val calls = LiveNotes.all().filter(LiveRules::isMissedCall)
        if (calls.isEmpty()) return emptyList()
        val busyUntil = CalendarReader.between(context, now, now + 60_000L).filter { it.begin <= now }.maxOfOrNull { it.end }
        val reply = LiveRules.reply(busyUntil)
        return calls.map { note ->
            val who = LiveRules.caller(note)
            LiveRules.callItem(note, LiveRules.number(who) ?: ContactNumbers.byName(context, who), reply)
        }
    }
}

/** A caller's number from their contact name, only when contacts access is already allowed. */
object ContactNumbers {
    fun byName(context: Context, name: String): String? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} = ?",
                arrayOf(name),
                null,
            )?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
    }
}

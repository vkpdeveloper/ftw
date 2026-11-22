package com.vkpdeveloper.ftw.actions

import android.app.SearchManager
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.provider.MediaStore
import java.util.Locale

/**
 * Intents that finish a job in the right app without FTW touching it: each
 * opens the app on the right screen with the details filled in, and the user
 * does the last tap there (Send, confirm ride, UPI PIN). Never accessibility,
 * never sending for the user (Play policy).
 */
internal object AppIntents {
    const val UBER = "com.ubercab"
    const val OLA = "com.olacabs.customer"

    /** Turn-by-turn where the app takes it, a map search everywhere else. */
    fun navigate(destination: String, mode: String?): List<Intent> {
        val travel = when (mode) {
            "walk" -> "&mode=w"
            "bike" -> "&mode=b"
            "two_wheeler" -> "&mode=l"
            else -> ""
        }
        return listOf(
            view("google.navigation:q=${Uri.encode(destination)}$travel"),
            view("geo:0,0?q=${Uri.encode(destination)}"),
        )
    }

    /** A ride with the drop already set. The user confirms pickup and price in the app. */
    fun rides(drop: String): List<Intent> = listOf(
        view(uberLink(drop)).setPackage(UBER),
        view("olacabs://app/launch?drop_name=${Uri.encode(drop)}").setPackage(OLA),
    )

    internal fun uberLink(drop: String) =
        "https://m.uber.com/ul/?action=setPickup&pickup=my_location&dropoff[formatted_address]=${Uri.encode(drop)}"

    fun playFromSearch(query: String): Intent =
        Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .putExtra(SearchManager.QUERY, query)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")

    fun email(to: String?, subject: String?, body: String?): Intent =
        Intent(Intent.ACTION_SENDTO, Uri.parse(mailto(to, subject, body)))

    internal fun mailto(to: String?, subject: String?, body: String?): String {
        val query = listOfNotNull(
            subject?.let { "subject=${Uri.encode(it)}" },
            body?.let { "body=${Uri.encode(it)}" },
        ).joinToString("&")
        return "mailto:" + Uri.encode(to.orEmpty(), "@.+,") + if (query.isEmpty()) "" else "?$query"
    }

    fun shareText(text: String): Intent =
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)

    /** The UPI app asks for the PIN, so nothing is paid from here. */
    fun upi(vpa: String, payee: String?, amount: Double?, note: String?): Intent? =
        upiLink(vpa, payee, amount, note)?.let(::view)

    internal fun upiLink(vpa: String, payee: String?, amount: Double?, note: String?): String? {
        if (!UPI_ID.matches(vpa)) return null
        return buildString {
            append("upi://pay?pa=").append(Uri.encode(vpa))
            payee?.let { append("&pn=").append(Uri.encode(it)) }
            amount?.let { append("&am=").append(String.format(Locale.US, "%.2f", it)) }
            note?.let { append("&tn=").append(Uri.encode(it)) }
            append("&cu=INR")
        }
    }

    /** The calendar app's own new-event screen, filled in. The user saves it there. */
    fun calendarEvent(title: String, begin: Long, end: Long, allDay: Boolean, place: String?): Intent =
        Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, allDay)
            .apply { place?.let { putExtra(CalendarContract.Events.EVENT_LOCATION, it) } }

    /** A chat opened on [number] with [text] typed in. The user taps Send in that app. */
    fun message(app: MessageApp, number: String, text: String): List<Intent> = when (app) {
        MessageApp.WHATSAPP -> listOf(view(whatsAppLink(number, text)))
        MessageApp.SMS, MessageApp.SIGNAL -> listOf(
            Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)).putExtra("sms_body", text),
            shareText(text),
        )
        // Telegram can't open a chat by phone number, so the user picks the chat there.
        MessageApp.TELEGRAM -> listOf(shareText(text))
    }

    internal fun whatsAppLink(number: String, text: String) =
        "https://api.whatsapp.com/send?phone=${number.filter(Char::isDigit)}&text=${Uri.encode(text)}"

    private fun view(uri: String) = Intent(Intent.ACTION_VIEW, Uri.parse(uri))

    val UPI_ID = Regex("^[A-Za-z0-9._-]{2,256}@[A-Za-z][A-Za-z0-9.-]{1,63}$")
}

/** The messaging apps a one-line message can go through (N44, A45). */
enum class MessageApp(val label: String, val packages: List<String>, val spoken: List<String>) {
    WHATSAPP("WhatsApp", listOf("com.whatsapp", "com.whatsapp.w4b"), listOf("WhatsApp", "wa")),
    TELEGRAM("Telegram", listOf("org.telegram.messenger", "org.telegram.messenger.web"), listOf("Telegram")),
    SIGNAL("Signal", listOf("org.thoughtcrime.securesms"), listOf("Signal")),

    /** The phone's default SMS app, whatever it is called. */
    SMS("SMS", emptyList(), listOf("SMS", "text", "text message", "Messages")),
}

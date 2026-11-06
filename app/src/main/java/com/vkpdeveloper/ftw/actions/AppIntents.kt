package com.vkpdeveloper.ftw.actions

import android.app.SearchManager
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore

/**
 * Intents that finish a job in the right app without FTW touching that app:
 * each one opens the app on the right screen with the details filled in, and
 * the user does the last tap there (send, confirm ride, enter UPI PIN). No
 * accessibility, no sending on the user's behalf.
 */
object AppIntents {

    const val WHATSAPP = "com.whatsapp"
    const val WHATSAPP_BUSINESS = "com.whatsapp.w4b"
    const val TELEGRAM = "org.telegram.messenger"
    const val UBER = "com.ubercab"
    const val OLA = "com.olacabs.customer"
    const val GOOGLE_MAPS = "com.google.android.apps.maps"

    /** Turn-by-turn in Google Maps when it is there; any maps app otherwise. */
    fun navigate(destination: String, mode: String? = null): List<Intent> {
        val modeParam = when (mode) {
            "walk" -> "&mode=w"
            "bike" -> "&mode=b"
            "two_wheeler" -> "&mode=l"
            else -> ""
        }
        return listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(destination)}$modeParam")),
            Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(destination)}")),
        )
    }

    /**
     * A ride with the drop already set. Coordinates come from the phone's
     * geocoder when it has them; Uber also takes a plain address.
     */
    fun ride(app: String, drop: String, latitude: Double?, longitude: Double?): Intent? = when (app) {
        UBER -> {
            val uri = StringBuilder("https://m.uber.com/ul/?action=setPickup&pickup=my_location")
                .append("&dropoff[formatted_address]=").append(Uri.encode(drop))
            if (latitude != null && longitude != null) {
                uri.append("&dropoff[latitude]=").append(latitude)
                    .append("&dropoff[longitude]=").append(longitude)
            }
            Intent(Intent.ACTION_VIEW, Uri.parse(uri.toString())).setPackage(UBER)
        }
        // Ola only reads coordinates; without them it opens on pickup.
        OLA -> Intent(
            Intent.ACTION_VIEW,
            Uri.parse(
                if (latitude != null && longitude != null) "olacabs://app/launch?drop_lat=$latitude&drop_lng=$longitude&drop_name=${Uri.encode(drop)}"
                else "olacabs://app/launch",
            ),
        ).setPackage(OLA)
        else -> null
    }

    /** Media apps that handle "play from search" start playing [query] directly. */
    fun playFromSearch(query: String, packageName: String?): Intent =
        Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .putExtra(SearchManager.QUERY, query)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            .apply { if (packageName != null) setPackage(packageName) }

    fun webSearch(query: String): List<Intent> = listOf(
        Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query),
        Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=${Uri.encode(query)}")),
    )

    /** Only web links: other schemes could start anything. */
    fun openUrl(url: String): Intent? {
        val uri = Uri.parse(url.trim())
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank()) return null
        return Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
    }

    fun email(to: String?, subject: String?, body: String?): Intent {
        val query = listOfNotNull(
            subject?.let { "subject=${Uri.encode(it)}" },
            body?.let { "body=${Uri.encode(it)}" },
        ).joinToString("&")
        val uri = "mailto:${Uri.encode(to.orEmpty(), "@.+")}" + if (query.isEmpty()) "" else "?$query"
        return Intent(Intent.ACTION_SENDTO, Uri.parse(uri))
    }

    fun share(text: String): Intent = Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text),
        null,
    )

    /** The user's UPI app asks for the PIN, so nothing is paid from here. */
    fun upi(vpa: String, payee: String?, amount: Double?, note: String?): Intent? {
        if (!UPI_ID.matches(vpa)) return null
        val uri = StringBuilder("upi://pay?pa=").append(Uri.encode(vpa))
        payee?.let { uri.append("&pn=").append(Uri.encode(it)) }
        amount?.let { uri.append("&am=").append(String.format(java.util.Locale.US, "%.2f", it)) }
        note?.let { uri.append("&tn=").append(Uri.encode(it)) }
        uri.append("&cu=INR")
        return Intent(Intent.ACTION_VIEW, Uri.parse(uri.toString()))
    }

    /** A chat opened on [number] with [text] typed in. The user taps send. */
    fun message(channel: MessageChannel, number: String?, text: String): Intent? {
        val digits = number?.filter { it.isDigit() || it == '+' }
        return when (channel) {
            MessageChannel.WHATSAPP -> {
                val to = digits?.removePrefix("+")?.takeIf { it.length >= 7 } ?: return null
                Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$to?text=${Uri.encode(text)}")).setPackage(WHATSAPP)
            }
            MessageChannel.SMS -> {
                val to = digits?.takeIf { it.length >= 3 } ?: return null
                Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$to")).putExtra("sms_body", text)
            }
            // Telegram can't be opened on a phone number's chat, so it shares
            // the text and the user picks the chat.
            MessageChannel.TELEGRAM ->
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).setPackage(TELEGRAM)
        }
    }

    enum class MessageChannel(val label: String, val id: String) {
        WHATSAPP("WhatsApp", "whatsapp"),
        SMS("SMS", "sms"),
        TELEGRAM("Telegram", "telegram");

        companion object {
            fun from(id: String?): MessageChannel? = entries.firstOrNull { it.id == id }
        }
    }

    val UPI_ID = Regex("^[A-Za-z0-9._-]{2,256}@[A-Za-z][A-Za-z0-9.-]{1,63}$")
}

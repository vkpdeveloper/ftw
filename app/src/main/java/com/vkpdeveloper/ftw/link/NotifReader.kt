package com.vkpdeveloper.ftw.link

import android.app.Notification
import android.os.Bundle
import androidx.core.app.NotificationCompat
import com.vkpdeveloper.ftw.otp.OtpParser
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything a notification says in words, for the history computers keep:
 * its long text as well as its short one, each line of a bundled one, and
 * every message a chat still holds, older ones Android calls historic
 * included. Sign-in codes are hidden before anything is kept, as
 * [com.vkpdeveloper.ftw.otp.OtpOnHome] never keeps the message of one.
 */
internal object NotifReader {
    const val CODE_MASK = "••••••"

    /** Null when it says nothing in words. */
    fun read(key: String, pkg: String, appName: String, postTime: Long, n: Notification): JSONObject? {
        val extras = n.extras ?: Bundle()
        val style = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) }.getOrNull()
        val said = style?.let { it.historicMessages + it.messages }.orEmpty()
            .filter { !it.text.isNullOrBlank() || it.person?.name != null }
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty().mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
        val title = words(extras, Notification.EXTRA_TITLE)
        val bigTitle = words(extras, Notification.EXTRA_TITLE_BIG)
        val text = wholeText(
            listOfNotNull(
                bigTitle.takeIf { title.isNotEmpty() && it != title },
                words(extras, Notification.EXTRA_TEXT),
                words(extras, Notification.EXTRA_BIG_TEXT),
            ),
        )
        val short = title.ifEmpty { bigTitle }
        // The words an app gives for reading aloud, when it shows nothing Android can read (a layout of its own).
        val spoken = if (short.isEmpty() && text.isEmpty() && said.isEmpty() && lines.isEmpty()) n.tickerText?.toString()?.trim().orEmpty() else ""
        if (short.isEmpty() && text.isEmpty() && said.isEmpty() && lines.isEmpty() && spoken.isEmpty()) return null

        var hid = false
        fun safe(words: String): String = hideCodes(words).also { if (it != words) hid = true }
        return JSONObject()
            .put("key", key)
            .put("pkg", pkg)
            .put("appName", appName)
            .put("title", safe(short))
            .put("text", safe(text.ifEmpty { spoken }))
            .put("time", postTime)
            .apply {
                words(extras, Notification.EXTRA_SUB_TEXT).ifEmpty { words(extras, Notification.EXTRA_SUMMARY_TEXT) }.takeIf { it.isNotEmpty() }?.let { put("subText", safe(it)) }
                n.category?.let { put("category", it) }
                if (extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0 || extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)) put(NotifLogBook.PROGRESS, true)
                if (lines.isNotEmpty()) put("lines", JSONArray().apply { lines.forEach { put(safe(it)) } })
                if (style != null && said.isNotEmpty()) {
                    put("conversation", LinkRichNotifications.conversation(n, key, style))
                    put(
                        "messages",
                        JSONArray().apply {
                            said.forEach { message ->
                                put(
                                    JSONObject()
                                        .put("sender", LinkRichNotifications.senderName(style, message.person))
                                        .put("text", safe(message.text?.toString().orEmpty()))
                                        .put("time", message.timestamp)
                                        .apply { if (LinkRichNotifications.isMe(style, message.person)) put("me", true) },
                                )
                            }
                        },
                    )
                }
                if (hid) put("codeHidden", true)
            }
    }

    private fun words(extras: Bundle, key: String): String = extras.getCharSequence(key)?.toString()?.trim().orEmpty()

    /** [parts] under each other, leaving out one that another already says in full. */
    internal fun wholeText(parts: List<String>): String {
        // "The plan for Fri…" is said in full by "The plan for Friday".
        fun flat(s: String) = s.replace(SPACES, " ").trimEnd('.', '…', ' ')
        val kept = parts.filter { it.isNotBlank() }.distinct()
        return kept.filter { part -> kept.none { it !== part && flat(it).contains(flat(part)) && (it.length > part.length || kept.indexOf(it) < kept.indexOf(part)) } }
            .joinToString("\n")
    }

    /** [text] with each sign-in code [OtpParser] finds in it replaced by dots. */
    internal fun hideCodes(text: String): String {
        var out = text
        repeat(MAX_CODES) {
            val code = OtpParser.parse("", out)?.code ?: return out
            val plain = code.filter { it.isLetterOrDigit() }
            val anyway = Regex("""(?<![\p{L}\p{N}])""" + plain.map { Regex.escape(it.toString()) }.joinToString("""[\s\-\u2010-\u2015\u2212]*""") + """(?![\p{L}\p{N}])""")
            val next = out.replace(anyway, CODE_MASK)
            if (next == out) return out
            out = next
        }
        return out
    }

    private const val MAX_CODES = 6
    private val SPACES = Regex("""\s+""")
}

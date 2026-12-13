package com.vkpdeveloper.ftw.link

import java.net.URLDecoder

/**
 * Which notification in the shade is a texting app's notice of one SMS
 * conversation, and which of its buttons marks it read. Plain Kotlin, so it
 * can be tested without a phone.
 */
object ConversationMatch {
    /** `Notification.Action.SEMANTIC_ACTION_MARK_AS_READ` (Android 9+). */
    const val SEMANTIC_MARK_AS_READ = 2

    /** Someone in an SMS thread: their number (or a sender id such as JD-HDFCBK-S) and contact name. */
    data class Person(val address: String, val name: String? = null)

    /**
     * What a notification says about its conversation: its title, a
     * MessagingStyle conversation title, whether it is a group, and who wrote
     * its messages, as names and as `tel:` addresses. The phone's own owner
     * (a message with no sender) is not among [senders].
     */
    data class Shown(
        val title: String,
        val conversationTitle: String = "",
        val group: Boolean = false,
        val senders: List<String> = emptyList(),
    )

    /**
     * Whether [shown] is about the thread of [people]. One person's thread
     * takes a notification that is not a group, names them (by contact name,
     * number or sender id) and has no message from anyone else. A group
     * thread takes a group notification whose every sender is in the thread,
     * that shows everyone in the thread (as a sender or named in its title),
     * and whose title, where it lists people, lists no one else. When the
     * notification can't show that much, it is left alone. [homeCode] is the
     * phone's own calling code ("91"), for numbers written without one.
     */
    fun matches(people: List<Person>, shown: Shown, homeCode: String? = null): Boolean {
        if (people.isEmpty()) return false
        val senders = shown.senders.map(::clean).filter { it.isNotBlank() }
        if (people.size == 1) {
            if (shown.group) return false
            val person = people.first()
            val named = fits(person, shown.title, homeCode) || fits(person, shown.conversationTitle, homeCode) || senders.any { fits(person, it, homeCode) }
            return named && senders.all { fits(person, it, homeCode) }
        }
        if (!shown.group || senders.isEmpty()) return false
        if (!senders.all { sender -> people.any { fits(it, sender, homeCode) } }) return false
        val lists = listOf(shown.title, shown.conversationTitle).map(::listed)
        // "Riya, Sam" is another group, though only Riya wrote in it.
        if (lists.any { names -> names.size > 1 && names.any { name -> people.none { fits(it, name, homeCode) } } }) return false
        val named = lists.flatten()
        return people.all { person -> senders.any { fits(person, it, homeCode) } || named.any { fits(person, it, homeCode) } }
    }

    /** A title's names: "Riya, Dev & Sam" as three, a group's own name as one. */
    private fun listed(title: String): List<String> = title.split(',', '&').map { it.trim() }.filter { it.isNotEmpty() }

    /** A button that marks the conversation read: Android's own meaning for it, else its words. */
    fun marksRead(semanticAction: Int, title: CharSequence?): Boolean {
        if (semanticAction == SEMANTIC_MARK_AS_READ) return true
        val words = title?.toString()?.trim()?.lowercase() ?: return false
        return words == "mark as read" || words == "mark read" || words == "mark all as read"
    }

    private fun fits(person: Person, raw: String, homeCode: String?): Boolean {
        val text = clean(raw)
        if (text.isBlank()) return false
        if (sameNumber(person.address, text, homeCode)) return true
        if (sameText(person.address, text)) return true
        val core = senderCore(person.address)
        if (core != null && (core == senderCore(text) || sameText(core, text))) return true
        return !person.name.isNullOrBlank() && sameText(person.name, text)
    }

    /**
     * Two phone numbers that are the same whole number, seven digits at
     * least. A number written with its country code (+91…, 0091…) keeps it,
     * so +1 202… and +91 202… differ. One written without (a trunk 0 aside)
     * takes [homeCode], the phone's own; with no home code known, it agrees
     * with a full number only as all of it after a one to three digit code.
     */
    fun sameNumber(a: String, b: String, homeCode: String? = null): Boolean {
        val x = dialable(a, homeCode) ?: return false
        val y = dialable(b, homeCode) ?: return false
        if (x.international == y.international) return x.digits == y.digits
        val (full, local) = if (x.international) x to y else y to x
        return full.digits.length - local.digits.length in 1..3 && full.digits.endsWith(local.digits)
    }

    private class Dialable(val digits: String, val international: Boolean)

    private fun dialable(text: String, homeCode: String?): Dialable? {
        val trimmed = text.trim()
        if (trimmed.any { it.isLetter() }) return null
        val digits = trimmed.filter { it.isDigit() }
        if (trimmed.startsWith("+")) return Dialable(digits, true).takeIf { digits.length >= 7 }
        if (trimmed.startsWith("00")) return Dialable(digits.drop(2), true).takeIf { it.digits.length >= 7 }
        val national = digits.trimStart('0')
        if (national.length < 7) return null
        val code = homeCode?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }
        return if (code != null) Dialable(code + national, true) else Dialable(national, false)
    }

    private fun sameText(a: String, b: String) = a.isNotBlank() && a.trim().equals(b.trim(), ignoreCase = true)

    /** The middle of an Indian sender id ("JD-HDFCBK-S" -> "HDFCBK"), which some texting apps show alone. */
    private fun senderCore(address: String): String? =
        Regex("^[A-Z0-9]{2}-([A-Z0-9]{3,12})(-[A-Z])?$", RegexOption.IGNORE_CASE).find(address.trim())?.groupValues?.get(1)?.uppercase()

    /**
     * A person's `tel:` or `sms:` address as its number; names as they are.
     * Any other address (a contacts lookup `content://` one, `mailto:`) says
     * nothing about the number, so it counts as blank and is left out.
     */
    private fun clean(text: String): String {
        val trimmed = text.trim()
        val scheme = listOf("tel:", "sms:", "smsto:", "mms:").firstOrNull { trimmed.startsWith(it, ignoreCase = true) }
            ?: return if (OTHER_ADDRESS.containsMatchIn(trimmed)) "" else trimmed
        val rest = trimmed.substring(scheme.length)
        // URLDecoder reads "+" as a space; in a tel: address it is the country code's.
        return runCatching { URLDecoder.decode(rest.replace("+", "%2B"), "UTF-8") }.getOrDefault(rest)
    }

    private val OTHER_ADDRESS = Regex("^(mailto:|[a-z][a-z0-9+.-]*://)", RegexOption.IGNORE_CASE)

    /**
     * Threads the phone now counts as read that had unread texts at the last
     * look: read on the phone. A count that only went down (a text deleted)
     * is not a read, so computers keep their own mark for it.
     */
    fun readSince(before: Map<Long, Int>, after: Map<Long, Int>): List<Long> =
        before.filter { (thread, count) -> count > 0 && (after[thread] ?: 0) == 0 }.keys.sorted()

    /**
     * What a notification had heard when it was answered: the time of its
     * newest message from someone else (MessagingStyle), else null, and its
     * own time.
     */
    data class Heard(val newestIncoming: Long?, val posted: Long)

    /**
     * Whether a notification, looked at again after a reply, still holds
     * only what was answered: no message from someone else came in since.
     * Without messages to compare, only an untouched notification counts.
     */
    fun nothingNewer(answered: Heard, now: Heard): Boolean {
        val before = answered.newestIncoming
        val after = now.newestIncoming
        return when {
            before != null && after != null -> after <= before
            before == null && after == null -> now.posted == answered.posted
            else -> false
        }
    }
}

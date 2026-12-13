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
     * number or sender id) and has no message from anyone else; a group
     * thread takes a group notification whose every sender is in the thread.
     */
    fun matches(people: List<Person>, shown: Shown): Boolean {
        if (people.isEmpty()) return false
        val senders = shown.senders.map(::clean).filter { it.isNotBlank() }
        if (people.size == 1) {
            if (shown.group) return false
            val person = people.first()
            val named = fits(person, shown.title) || fits(person, shown.conversationTitle) || senders.any { fits(person, it) }
            return named && senders.all { fits(person, it) }
        }
        if (!shown.group || senders.isEmpty()) return false
        return senders.all { sender -> people.any { fits(it, sender) } }
    }

    /** A button that marks the conversation read: Android's own meaning for it, else its words. */
    fun marksRead(semanticAction: Int, title: CharSequence?): Boolean {
        if (semanticAction == SEMANTIC_MARK_AS_READ) return true
        val words = title?.toString()?.trim()?.lowercase() ?: return false
        return words == "mark as read" || words == "mark read" || words == "mark all as read"
    }

    private fun fits(person: Person, raw: String): Boolean {
        val text = clean(raw)
        if (text.isBlank()) return false
        if (sameNumber(person.address, text)) return true
        if (sameText(person.address, text)) return true
        val core = senderCore(person.address)
        if (core != null && (core == senderCore(text) || sameText(core, text))) return true
        return !person.name.isNullOrBlank() && sameText(person.name, text)
    }

    /** Two phone numbers that agree on their last ten digits, or on all of a shorter one. Seven digits at least. */
    fun sameNumber(a: String, b: String): Boolean {
        if (a.any { it.isLetter() } || b.any { it.isLetter() }) return false
        val x = a.filter { it.isDigit() }
        val y = b.filter { it.isDigit() }
        if (x.length < 7 || y.length < 7) return false
        return x.takeLast(10) == y.takeLast(10)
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
        return runCatching { URLDecoder.decode(trimmed.substring(scheme.length), "UTF-8") }.getOrDefault(trimmed.substring(scheme.length))
    }

    private val OTHER_ADDRESS = Regex("^(mailto:|[a-z][a-z0-9+.-]*://)", RegexOption.IGNORE_CASE)

    /** Threads whose unread count went down between two looks: read on the phone (or a text deleted). */
    fun readSince(before: Map<Long, Int>, after: Map<Long, Int>): List<Long> =
        before.filter { (thread, count) -> count > 0 && (after[thread] ?: 0) < count }.keys.sorted()
}

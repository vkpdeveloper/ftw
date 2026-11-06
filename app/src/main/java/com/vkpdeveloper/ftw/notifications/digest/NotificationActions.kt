package com.vkpdeveloper.ftw.notifications.digest

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.QuickAi
import com.vkpdeveloper.ftw.ai.QuickEvent
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.notifications.history.NotificationHistory

/**
 * What a notification line can turn into: the home line for a person waiting
 * on the user (N33), a short catch-up on a busy group (N37) and a task (N40).
 */
object NotificationActions {
    /**
     * People who wrote one to one, asked something, and have waited a while
     * with the notification still showing. Oldest wait first.
     */
    internal fun waiting(
        live: Collection<NotificationHistory.Live>,
        isDismissed: (NotificationHistory.Live) -> Boolean,
        now: Long = System.currentTimeMillis(),
    ): List<NotificationHistory.Live> = live
        .filter { NotificationDigest.fromPerson(it) && !it.isGroup && it.lastSender != NotificationHistory.ME }
        .filter { now - it.postedAt >= WAIT_MS && !isDismissed(it) }
        .filter { asks(it.lastText) }
        .sortedBy { it.postedAt }

    internal fun asks(text: String): Boolean = '?' in text || ASKS.containsMatchIn(text.lowercase())

    data class CatchUp(val lines: List<String>, val seen: Int)

    /** Two to five lines on what a chat said, from the messages FTW kept. */
    suspend fun catchUp(context: Context, item: NotificationHistory.Live): CatchUp? {
        val since = System.currentTimeMillis() - DAY_MS
        val messages = runCatching { NotificationHistory.conversation(context, item.pkg, item.conversation, since) }
            .getOrDefault(emptyList()).sortedBy { it.postedAt }
        if (messages.isEmpty()) return null
        val chat = messages.joinToString("\n") { "${it.sender.ifBlank { "Someone" }}: ${it.text.take(400)}" }
        val text = ask(context, CATCH_UP_RULES, chat, "${messages.size} messages from one chat") ?: return null
        val lines = text.lines().map { it.trim().trimStart('-', '*', '•', ' ') }.filter { it.isNotEmpty() }.take(5)
        return CatchUp(lines.ifEmpty { return null }, messages.size)
    }

    /**
     * The task a notification asks for, ready for the Tasks field: under ten
     * words, then a day word the field reads ("Send deck to Arun thursday").
     */
    suspend fun taskFrom(context: Context, item: NotificationHistory.Live): String {
        val who = item.conversation.ifBlank { item.lastSender }
        val plain = item.lastText.lines().first().take(80)
        val answer = ask(context, TASK_RULES, "From $who: ${item.lastText.take(600)}", "1 notification")
        return answer?.let(::parseTask) ?: plain
    }

    /** "Send deck to Arun | thursday" -> "Send deck to Arun thursday"; "none" drops the day. */
    internal fun parseTask(answer: String): String? {
        val line = answer.lines().firstOrNull { it.isNotBlank() }?.trim()?.trim('"') ?: return null
        val task = line.substringBefore('|').trim().split(Regex("\\s+")).take(10).joinToString(" ")
        if (task.isEmpty()) return null
        val day = line.substringAfter('|', "").trim().lowercase()
        return if (day.isEmpty() || day == "none") task else "$task $day"
    }

    private suspend fun ask(context: Context, rules: String, input: String, sent: String): String? {
        val ai = QuickAi(context, AiSurface.NOTIFICATIONS)
        if (ai.unavailable() != null) return null
        return runCatching {
            val out = StringBuilder()
            ai.ask(rules, listOf(CodexInputItem.Message("user", input)), cacheKey = CACHE_KEY, sent = listOf(sent))
                .collect { if (it is QuickEvent.Text) out.append(it.delta) }
            out.toString().trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    const val CACHE_KEY = "ftw-notes-actions"
    private const val WAIT_MS = 15 * 60 * 1000L
    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private val ASKS = Regex("\\b(can you|could you|will you|would you|let me know|please|call me|reply|are you|did you|when are|what time)\\b")

    private val CATCH_UP_RULES = """
        Below are messages from one chat, oldest first. Catch the user up in two to five short lines, one per line, no bullets: plans, decisions, anything asked of everyone. Keep names exactly as written. End with what the user needs to do, or "Nothing for you to do."
    """.trimIndent()

    private val TASK_RULES = """
        Turn this notification into one task for the user. Answer on one line: the task in under ten plain words starting with a verb, a bar, then the day it is due as one word (today, tomorrow, monday to sunday) or none. Example: "Send deck to Arun | thursday".
    """.trimIndent()
}

package com.vkpdeveloper.ftw.notifications.digest

import android.app.ActivityOptions
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.vkpdeveloper.ftw.actions.ActionsSettings
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.QuickAi
import com.vkpdeveloper.ftw.ai.QuickEvent
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.notifications.history.HistoryNote
import com.vkpdeveloper.ftw.notifications.history.NotificationHistory

/**
 * Replying from FTW (N34): the chat's own reply action carries the text, so
 * the message goes out through that app without opening it. Nothing is sent
 * until the user taps Send.
 */
object NotificationReply {
    /** The last few messages of that chat, oldest first. */
    suspend fun recent(context: Context, item: NotificationHistory.Live): List<HistoryNote> =
        runCatching {
            NotificationHistory.conversation(context, item.pkg, item.conversation, System.currentTimeMillis() - TWO_DAYS_MS)
        }.getOrDefault(emptyList()).sortedBy { it.postedAt }.takeLast(SHOWN)

    fun canReply(item: NotificationHistory.Live) = item.reply != null

    /** Three short replies in the user's voice, or none when AI can't help right now. */
    suspend fun drafts(context: Context, item: NotificationHistory.Live, messages: List<HistoryNote>): List<String> {
        val ai = QuickAi(context, AiSurface.NOTIFICATIONS)
        if (ai.unavailable() != null) return emptyList()
        val style = ActionsSettings(context).config.writing
        val voice = listOfNotNull(
            style.friends.takeIf { it.isNotBlank() }?.let { "The user writes like this: $it." },
            style.neverSay.takeIf { it.isNotEmpty() }?.let { "Never use: ${it.joinToString(", ")}." },
        ).joinToString(" ")
        val chat = messages.ifEmpty { null }?.joinToString("\n") { "${it.sender.ifBlank { item.conversation }}: ${it.text}" }
            ?: "${item.lastSender.ifBlank { item.conversation }}: ${item.lastText}"
        val text = runCatching {
            val out = StringBuilder()
            ai.ask(
                instructions = "$DRAFT_RULES $voice".trim(),
                input = listOf(CodexInputItem.Message("user", chat)),
                cacheKey = CACHE_KEY,
                sent = listOf("${messages.size.coerceAtLeast(1)} messages from one chat"),
            ).collect { if (it is QuickEvent.Text) out.append(it.delta) }
            out.toString()
        }.getOrNull() ?: return emptyList()
        return parseDrafts(text)
    }

    internal fun parseDrafts(text: String): List<String> =
        text.lines()
            .map { it.trim().trimStart('-', '*', '•', ' ').replace(Regex("^\\d+[.)]\\s*"), "").trim('"', ' ') }
            .filter { it.isNotEmpty() && it.length <= 120 }
            .distinct()
            .take(3)

    /** Sends [text] through the chat's reply action. False when the app has since dropped it. */
    fun send(context: Context, item: NotificationHistory.Live, text: String): Boolean {
        val action = item.reply ?: return false
        val inputs = action.remoteInputs ?: return false
        val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
        val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(inputs, intent, results)
        return try {
            action.actionIntent.send(context, 0, intent)
            NotificationDigest.dismiss(context, item)
            true
        } catch (_: PendingIntent.CanceledException) {
            false
        }
    }

    /** Opens the exact chat or item, as tapping the notification would. */
    fun open(item: NotificationHistory.Live): Boolean = item.open?.sendFromHome() ?: false

    /**
     * The app made this intent in the background. Since Android 14 the sender
     * lends its own right to start activities, which home has while it shows.
     */
    private fun PendingIntent.sendFromHome(): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
            } else {
                @Suppress("DEPRECATION")
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            }
            send(null, 0, null, null, null, null, ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(mode).toBundle())
        } else {
            send()
        }
        true
    } catch (_: PendingIntent.CanceledException) {
        false
    }

    const val CACHE_KEY = "ftw-notes-reply"
    private const val SHOWN = 3
    private const val TWO_DAYS_MS = 2 * 24 * 60 * 60 * 1000L
    private const val DRAFT_RULES =
        "Below is the end of a chat. Write three different short replies the user could send next, one per line, under twelve words each, plain text, no numbering, no quotes. Match the chat's language and tone. Don't promise anything the chat doesn't support."
}

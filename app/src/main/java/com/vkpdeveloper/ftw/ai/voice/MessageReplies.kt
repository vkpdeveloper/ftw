package com.vkpdeveloper.ftw.ai.voice

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.notifications.digest.NotificationReply
import com.vkpdeveloper.ftw.notifications.history.NotificationHistory

/**
 * Replying by voice (N59): only to a chat whose message is still in the
 * shade, through that app's own reply, and only after the user has heard or
 * seen the reply and said send.
 */
object MessageReplies {
    const val TOOL = "reply_to_message"

    fun chat(context: Context, to: String): NotificationHistory.Live {
        if (!AiGate.allows(context, AiScope.NOTIFICATIONS))
            throw ToolInputException("scope_off", "Turn on Notifications in Settings > AI > What AI can use.")
        return NotificationHistory.live.value.values
            .filter { it.isMessage && it.reply != null && matches(to, it.conversation, it.lastSender) }
            .maxByOrNull { it.postedAt }
            ?: throw ToolInputException("no_chat", "I can reply only to a chat whose message is still in your notifications.")
    }

    fun send(context: Context, chat: NotificationHistory.Live, text: String) {
        if (!NotificationReply.send(context, chat, text))
            throw ToolInputException("reply_gone", "That chat can't take a reply any more. Open it to reply.")
    }

    /** "priya" finds "Priya Sharma" or a group where Priya wrote last. */
    internal fun matches(to: String, conversation: String, sender: String): Boolean {
        val name = to.trim().lowercase()
        if (name.length < 2) return false
        return conversation.lowercase().contains(name) || sender.lowercase().contains(name)
    }
}

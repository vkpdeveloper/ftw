package com.vkpdeveloper.ftw.assistant

import android.content.Context
import android.content.Intent
import com.vkpdeveloper.ftw.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Where the capsule sends the user when the answer is "do this in FTW":
 * MainActivity reads the extra and home (or Settings, or Chats) takes it
 * from [pending], clearing it once handled.
 */
enum class AssistantHandoff {
    /** Settings > AI, where the account is connected. */
    AI_SETTINGS,

    /** Home with the deep mode end card open. The note is still needed. */
    DEEP_MODE_END,

    /** A new chat seeded with today's assistant turns. */
    CHAT,

    /** Home on the Notifications view, from a batch's notification (N36). */
    NOTIFICATIONS,

    /** The saved chat in [chatId], from a scheduled ask's notification (N73). */
    SAVED_CHAT;

    companion object {
        private const val EXTRA = "com.vkpdeveloper.ftw.assistant.HANDOFF"
        private const val EXTRA_CHAT = "com.vkpdeveloper.ftw.assistant.CHAT_ID"

        val pending = MutableStateFlow<AssistantHandoff?>(null)

        /** The chat [SAVED_CHAT] opens. */
        @Volatile var chatId: String? = null
            private set

        internal fun chatIntent(context: Context, id: String): Intent =
            intent(context, SAVED_CHAT).putExtra(EXTRA_CHAT, id)

        internal fun intent(context: Context, handoff: AssistantHandoff): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA, handoff.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        /** Called by MainActivity for every intent it gets, after home has reset its view. */
        fun take(intent: Intent?) {
            val name = intent?.getStringExtra(EXTRA) ?: return
            intent.removeExtra(EXTRA)
            chatId = intent.getStringExtra(EXTRA_CHAT)
            intent.removeExtra(EXTRA_CHAT)
            pending.value = entries.firstOrNull { it.name == name }
        }

        /** Clears [handoff] if it is still the one waiting, so it is handled once. */
        fun consume(handoff: AssistantHandoff) {
            pending.compareAndSet(handoff, null)
        }
    }
}

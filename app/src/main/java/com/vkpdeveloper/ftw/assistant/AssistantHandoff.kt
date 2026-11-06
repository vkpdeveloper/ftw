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
    NOTIFICATIONS;

    companion object {
        private const val EXTRA = "com.vkpdeveloper.ftw.assistant.HANDOFF"

        val pending = MutableStateFlow<AssistantHandoff?>(null)

        internal fun intent(context: Context, handoff: AssistantHandoff): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA, handoff.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        /** Called by MainActivity for every intent it gets, after home has reset its view. */
        fun take(intent: Intent?) {
            val name = intent?.getStringExtra(EXTRA) ?: return
            intent.removeExtra(EXTRA)
            pending.value = entries.firstOrNull { it.name == name }
        }

        /** Clears [handoff] if it is still the one waiting, so it is handled once. */
        fun consume(handoff: AssistantHandoff) {
            pending.compareAndSet(handoff, null)
        }
    }
}

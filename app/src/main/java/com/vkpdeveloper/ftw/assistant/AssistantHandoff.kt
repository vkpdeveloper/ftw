package com.vkpdeveloper.ftw.assistant

import android.content.Context
import android.content.Intent
import com.vkpdeveloper.ftw.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Where the capsule sends the user when the answer is "do this in FTW":
 * MainActivity reads the extra and home (or Settings) takes it
 * from [pending], clearing it once handled.
 */
enum class AssistantHandoff {
    /** Settings > AI, where the account is connected. */
    AI_SETTINGS,

    /** Home with the deep mode end card open. The note is still needed. */
    DEEP_MODE_END,

    /** Settings > Computers, from a tap on the phone's Connected notification or the remote. */
    COMPUTERS_SETTINGS,

    /** Settings > Computers > Pair a computer, from the remote with no computer paired. */
    PAIR_COMPUTER,

    /** Settings > Updates, installing, from a tap on the "ready to install" notification (full build). */
    UPDATE_INSTALL,

    /** Settings > Ponshi > What Ponshi can use, from the line under an empty chat. */
    AI_SCOPES;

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

        private const val QUESTION = "com.vkpdeveloper.ftw.assistant.CHAT_QUESTION"
        private const val ANSWER = "com.vkpdeveloper.ftw.assistant.CHAT_ANSWER"

        /** The bar pulled up into the full chat: the question and answer carry on there. */
        internal fun chatIntent(context: Context, question: String, answer: String): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(QUESTION, question)
                .putExtra(ANSWER, answer)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        /** The question and answer to open the chat with, taken once. */
        fun takeChat(intent: Intent?): Pair<String, String>? {
            val question = intent?.getStringExtra(QUESTION) ?: return null
            val answer = intent.getStringExtra(ANSWER).orEmpty()
            intent.removeExtra(QUESTION)
            intent.removeExtra(ANSWER)
            return question to answer
        }

        /** Clears [handoff] if it is still the one waiting, so it is handled once. */
        fun consume(handoff: AssistantHandoff) {
            pending.compareAndSet(handoff, null)
        }
    }
}

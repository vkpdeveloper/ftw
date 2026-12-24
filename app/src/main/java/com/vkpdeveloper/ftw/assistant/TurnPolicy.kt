package com.vkpdeveloper.ftw.assistant

/** Decides whose turn it is once a reply is on screen. [AssistantLoop] carries it out. */
internal object TurnPolicy {
    /** The least time a reply stays up after its last word was spoken. */
    const val AFTER_WORDS_MS = 700L

    /**
     * [AssistantReply.question] alone says whether an answer is wanted: it turns
     * false once a question has been asked too often. Silence never comes here,
     * so a microphone that heard nothing isn't opened again.
     *
     * @param aloud the request was spoken. A typed one never opens the microphone.
     */
    fun next(reply: AssistantReply, aloud: Boolean): NextTurn =
        when {
            reply.question -> if (aloud) NextTurn.LISTEN else NextTurn.STAY
            reply.closes && !reply.failed && !offersMore(reply) -> NextTurn.CLOSE
            else -> NextTurn.STAY
        }

    /** Time to notice a reply and read it, at an unhurried 200 words a minute. */
    fun readMs(text: String): Long = (1_000L + words(text) * 300L).coerceIn(1_800L, 12_000L)

    /** Time for a screen reader to say it: that takes longer, and nothing tells when it is done. */
    fun screenReaderMs(text: String): Long = (1_500L + words(text) * 450L).coerceAtMost(30_000L)

    private fun words(text: String) = text.split(' ', '\n').count { it.isNotBlank() }

    /** Something under the reply is waiting for a tap. */
    private fun offersMore(reply: AssistantReply) =
        reply.choices.isNotEmpty() || reply.blocked != null || reply.link != null ||
            reply.memorySuggestion != null || reply.sources.isNotEmpty()
}

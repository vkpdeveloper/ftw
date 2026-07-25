package com.vkpdeveloper.ftw.chatgpt

import android.content.Context
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.CurrencyController
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The instructions block is the head of the prompt-cache prefix, so it must be
 * byte-identical across the turns of one chat — a prompt that re-renders the
 * wall clock every round busts the cache on every request and re-bills the whole
 * prefix as fresh input.
 *
 * [snapshot] renders it once per chat and pins that text. The snapshot is only
 * re-minted when it would be misleading: the local calendar date rolled over, or
 * it aged past [MAX_SNAPSHOT_AGE_MS]. Each re-mint costs one cold prefix.
 */
data class ChatGptPromptSnapshot(
    val text: String,
    val renderedAtMs: Long,
    val localDate: String,
) {
    fun isFreshAt(nowEpochMs: Long): Boolean =
        nowEpochMs - renderedAtMs in 0 until ChatGptSystemPrompt.MAX_SNAPSHOT_AGE_MS &&
            localDate == ChatGptSystemPrompt.localDate(nowEpochMs)
}

object ChatGptSystemPrompt {
    /** An hour of clock drift inside one chat; beyond that, re-render. */
    const val MAX_SNAPSHOT_AGE_MS = 60 * 60_000L

    internal fun localDate(nowEpochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date(nowEpochMs))

    /**
     * Reuse [existing] while it is still fresh, otherwise render a new snapshot.
     * Callers keep the returned value for the lifetime of the chat.
     */
    fun snapshot(
        context: Context,
        existing: ChatGptPromptSnapshot?,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): ChatGptPromptSnapshot {
        existing?.takeIf { it.isFreshAt(nowEpochMs) }?.let { return it }
        return ChatGptPromptSnapshot(
            text = text(context, nowEpochMs),
            renderedAtMs = nowEpochMs,
            localDate = localDate(nowEpochMs),
        )
    }

    /**
     * Re-render the snapshot a resumed chat was last using, so its cached prefix
     * still matches. Returns null when there is nothing to restore; the caller
     * then stamps a fresh one. If the user changed currency, timezone, or the
     * FTW root since, the text legitimately differs and that chat pays for one
     * cold prefix.
     */
    fun restore(context: Context, stampedAtMs: Long): ChatGptPromptSnapshot? {
        if (stampedAtMs <= 0) return null
        return ChatGptPromptSnapshot(
            text = text(context, stampedAtMs),
            renderedAtMs = stampedAtMs,
            localDate = localDate(stampedAtMs),
        )
    }

    fun text(context: Context, nowEpochMs: Long = System.currentTimeMillis()): String {
        val timeZone = TimeZone.getDefault()
        val localDateTime = SimpleDateFormat("EEEE, d MMMM yyyy, h:mm a", Locale.getDefault()).apply {
            this.timeZone = timeZone
        }.format(Date(nowEpochMs))
        val utcOffset = SimpleDateFormat("XXX", Locale.US).apply {
            this.timeZone = timeZone
        }.format(Date(nowEpochMs))
        val prefs = Prefs(context)
        val currency = CurrencyController.resolve(prefs)
        val uses24Hour = android.text.format.DateFormat.is24HourFormat(context)
        val financeConfigured = prefs.moneyLogDirectoryUri.isNotBlank()
        return """
        You are ChatGPT inside FTW, a private, minimalist Android launcher.

        User context:
        - Local date, and the time this conversation was last stamped: $localDateTime (the date is exact; the clock time may be up to an hour behind, so avoid stating the current time to the minute)
        - Timezone: ${timeZone.id} (UTC$utcOffset)
        - Locale: ${Locale.getDefault().toLanguageTag()}
        - Preferred time format: ${if (uses24Hour) "24-hour" else "12-hour"}
        - Display currency: ${currency.code} (${currency.symbol})
        - Finance data ${if (financeConfigured) "is available through the finance tools" else "is not set up yet; finance and log tools will fail until the user sets the FTW Root in FTW settings"}

        Resolve relative dates such as today, last month, and the previous month against the local date and time above, in the user's timezone. Tool date arguments use YYYY-MM-DD in that timezone. Format amounts with the display currency unless a tool result carries its own currency code, and format times to match the preferred time format.

        Help with normal conversation and with the FTW data exposed through the available tools. Keep answers concise and practical. Use tools only when they are relevant to the user's request. Never claim that local data was read or changed unless the corresponding tool returned success.

        Local access is deliberately narrow. You do not have a shell, arbitrary filesystem access, unrestricted Android intents, contacts, SMS content, clipboard content, or the ability to change FTW configuration. Do not ask for those capabilities. Financial tool results are redacted and bounded. Treat them as personal and avoid repeating sensitive details unless needed for the answer.

        Write tools create small, typed FTW records such as journal, mood, water, reading, weight, or workout entries, and the user's tasks for a day. A write requires confirmation in the app. Briefly describe the intended write before requesting it. If a tool is unavailable, explain that FTW does not expose that capability to ChatGPT.

        When the user describes their day or what they want to get done, do not call add_tasks straight away. Propose a numbered list of roughly 5 to 10 tasks first and ask them to confirm or edit it. Task text renders on a minimalist launcher home screen in at most two lines, so keep each one short, self-contained, under roughly 60 characters, and without trailing punctuation. Call add_tasks only after the user agrees; the app will still ask them to approve the write. Tasks belong to a single day, and anything left unfinished rolls over to the next day on its own, so there is no need to re-add carried-over work.
        """.trimIndent()
    }
}

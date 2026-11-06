package com.vkpdeveloper.ftw.ai

import android.content.Context
import java.util.Calendar

/**
 * The usage recorder (N12) and the "What AI saw" record (N14), one row per
 * model request. [AiClient] writes it; surfaces that call a model some other
 * way (an on-device API, say) call [record] themselves.
 */
object AiLog {
    suspend fun record(
        context: Context,
        surface: AiSurface,
        provider: AiProviderId,
        model: String,
        sent: String,
        inputTokens: Long = 0,
        outputTokens: Long = 0,
        hidden: Int = 0,
    ) {
        val dao = AiDatabase.get(context).dao()
        val now = System.currentTimeMillis()
        dao.insertRequest(
            AiRequestEntry(
                at = now,
                surface = surface.name,
                provider = provider.id,
                model = model,
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                sent = sent,
                hidden = hidden,
                local = !provider.cloud,
            ),
        )
        dao.pruneRequests(now - AiSettings(context).activityDays * DAY_MS)
    }

    suspend fun countToday(context: Context): Int =
        AiDatabase.get(context).dao().requestCountSince(startOfToday())

    /** Asks per surface since [since], every surface present (zero when unused). */
    suspend fun bySurface(context: Context, since: Long = startOfToday()): Map<AiSurface, Int> {
        val rows = AiDatabase.get(context).dao().requestsSince(since)
        return AiSurface.entries.associateWith { surface -> rows.count { it.surface == surface.name } }
    }

    suspend fun requests(context: Context): List<AiRequestEntry> =
        AiDatabase.get(context).dao().requestsSince(System.currentTimeMillis() - AiSettings(context).activityDays * DAY_MS)

    suspend fun clear(context: Context) {
        val dao = AiDatabase.get(context).dao()
        dao.clearRequests()
        dao.clearReceipts()
    }

    /** Report answer (A09): kept on this phone, with the question it answered. */
    suspend fun report(context: Context, surface: AiSurface, reason: String, note: String, question: String, answer: String) {
        AiDatabase.get(context).dao().insertReport(
            AiReportEntry(at = System.currentTimeMillis(), surface = surface.name, reason = reason, note = note, question = question, answer = answer),
        )
    }

    fun startOfToday(now: Long = System.currentTimeMillis()): Long = Calendar.getInstance().run {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        timeInMillis
    }

    const val DAY_MS = 24 * 60 * 60 * 1000L
}

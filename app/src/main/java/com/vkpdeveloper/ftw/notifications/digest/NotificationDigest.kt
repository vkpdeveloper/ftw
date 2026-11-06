package com.vkpdeveloper.ftw.notifications.digest

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.QuickAi
import com.vkpdeveloper.ftw.ai.QuickEvent
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.notifications.ScamCheck
import com.vkpdeveloper.ftw.notifications.history.NotificationHistory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet

/**
 * Top of the Notifications view (N32): at most three things that need the
 * user, and a count of the rest. Rules pick the candidates (people writing
 * one to one, bills and deadlines, questions); the Quick model only picks
 * among them and writes each line. Counts are counted, never written.
 */
object NotificationDigest {
    data class Line(
        val key: String,
        val pkg: String,
        val text: String,
        val postedAt: Long,
        val isMessage: Boolean,
        /** Written by AI, so the view marks it Summary. */
        val summarized: Boolean,
    )

    data class Digest(val needsYou: List<Line>, val canWait: Int, val canWaitApps: Int)

    private val handled = MutableStateFlow<Set<String>>(emptySet())

    @Volatile private var restored = false

    /**
     * Notifications the user dealt with from FTW (replied, Done, Not now,
     * Later). Kept by key and post time, so a new message in that chat comes
     * back, and on disk so they stay handled after the app restarts.
     */
    val dismissed: StateFlow<Set<String>> = handled.asStateFlow()

    fun restore(context: Context) {
        if (restored) return
        restored = true
        val saved = store(context).getString(KEY_HANDLED, null).orEmpty().split('\n').filter { it.isNotEmpty() }
        handled.update { saved.toSet() + it }
    }

    fun dismiss(context: Context, item: NotificationHistory.Live) {
        restore(context)
        val next = handled.updateAndGet { (it + token(item)).toList().takeLast(MAX_HANDLED).toSet() }
        store(context).edit().putString(KEY_HANDLED, next.joinToString("\n")).apply()
    }

    private fun store(context: Context) = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)

    fun isDismissed(item: NotificationHistory.Live, dismissed: Set<String> = handled.value) = token(item) in dismissed

    private fun token(item: NotificationHistory.Live) = "${item.key}@${item.postedAt}"

    /** The model's last answer, reused until the notifications change. */
    @Volatile private var cached: Pair<String, List<Line>>? = null

    suspend fun build(context: Context, live: Collection<NotificationHistory.Live>): Digest {
        val showing = live.filterNot { isDismissed(it) }
        val candidates = candidates(showing).take(MAX_CANDIDATES)
        val signature = candidates.joinToString("|") { "${it.key}@${it.postedAt}" }
        val needs = when {
            candidates.isEmpty() -> emptyList()
            cached?.first == signature -> cached!!.second
            else -> (summarize(context, candidates) ?: candidates.take(MAX_LINES).map { it.plainLine() })
                .also { cached = signature to it }
        }
        val rest = showing.filter { item -> needs.none { it.key == item.key } }
        return Digest(needs, rest.size, rest.map { it.pkg }.distinct().size)
    }

    private suspend fun summarize(context: Context, candidates: List<NotificationHistory.Live>): List<Line>? {
        val ai = QuickAi(context, AiSurface.NOTIFICATIONS)
        if (ai.unavailable() != null) return null
        val list = candidates.mapIndexed { i, item ->
            "${i + 1}. ${appLabel(context, item.pkg)} | ${item.who()} | ${item.lastText.take(300)}"
        }.joinToString("\n")
        val answer = runCatching {
            val text = StringBuilder()
            ai.ask(
                instructions = INSTRUCTIONS,
                input = listOf(CodexInputItem.Message("user", list)),
                cacheKey = CACHE_KEY,
                sent = listOf("${candidates.size} notifications"),
            ).collect { if (it is QuickEvent.Text) text.append(it.delta) }
            text.toString()
        }.getOrNull() ?: return null
        return parse(answer, candidates)
    }

    /**
     * Notifications that may need the user, most likely first: a person
     * writing to them alone, then bills and deadlines, then any question.
     * Group chats and sales never count.
     */
    internal fun candidates(live: Collection<NotificationHistory.Live>): List<NotificationHistory.Live> =
        live.mapNotNull { item -> score(item).takeIf { it > 0 }?.let { item to it } }
            .sortedWith(compareByDescending<Pair<NotificationHistory.Live, Int>> { it.second }.thenByDescending { it.first.postedAt })
            .map { it.first }

    internal fun score(item: NotificationHistory.Live): Int {
        val text = "${item.conversation} ${item.lastText}".lowercase()
        if (PROMO.containsMatchIn(text)) return 0
        if (item.isGroup || item.lastSender == NotificationHistory.ME) return 0
        if (ScamCheck.reason(item.lastSender.ifBlank { item.conversation }, item.lastText) != null) return 0
        val person = fromPerson(item)
        var score = 0
        if (person) score += 3
        if (DEADLINE.containsMatchIn(text)) score += 2
        if (person && '?' in item.lastText) score += 1
        return score
    }

    /** A chat message from someone, not a bank or shop texting from a sender header like "AD-HDFCBK-S". */
    internal fun fromPerson(item: NotificationHistory.Live): Boolean =
        item.isMessage && !SENDER_HEADER.matches(item.lastSender.ifBlank { item.conversation }.trim())

    /** "2|Priya asked about Friday dinner" lines, in the model's order, at most three. */
    internal fun parse(answer: String, candidates: List<NotificationHistory.Live>): List<Line> =
        answer.lines().mapNotNull { row ->
            val index = row.substringBefore('|').trim().trimStart('-', ' ').trimEnd('.').toIntOrNull() ?: return@mapNotNull null
            val text = row.substringAfter('|', "").trim().trim('"')
            val item = candidates.getOrNull(index - 1) ?: return@mapNotNull null
            if (text.isEmpty()) return@mapNotNull null
            Line(item.key, item.pkg, text.take(80), item.postedAt, item.isMessage, summarized = true)
        }.distinctBy { it.key }.take(MAX_LINES)

    private fun NotificationHistory.Live.who() = lastSender.ifBlank { conversation }

    private fun NotificationHistory.Live.plainLine(): Line {
        val who = who()
        val text = if (who.isBlank() || lastText.startsWith(who)) lastText else "$who: $lastText"
        return Line(key, pkg, text.replace('\n', ' ').take(80), postedAt, isMessage, summarized = false)
    }

    fun appLabel(context: Context, pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    const val CACHE_KEY = "ftw-notes-digest"
    private const val MAX_LINES = 3
    private const val MAX_CANDIDATES = 8

    private const val STORE = "ftw_notification_digest"
    private const val KEY_HANDLED = "handled"
    private const val MAX_HANDLED = 200
    private val SENDER_HEADER = Regex("[A-Z]{2}-[A-Z0-9]{5,9}(-[A-Z])?")
    private val PROMO = Regex("\\b(sale|offer|cashback|coupon|discount|deal|% off|flat \\d+|limited time|shop now)\\b")
    private val DEADLINE = Regex("\\b(due|pay by|overdue|expires?|last date|renew|deadline|action required|confirm|by (mon|tue|wed|thu|fri|sat|sun|today|tomorrow|tonight))")

    private val INSTRUCTIONS = """
        Below are notifications on the user's phone, numbered. Pick at most three that need the user to do something: a person waiting for an answer, a bill or deadline, something to confirm. Skip anything that can wait.
        For each pick write one line: the number, a bar, then under eight plain words saying who wants what, like "1|Priya asked about Friday dinner" or "3|Card bill due Monday". Keep names and amounts as written. No other text. If none need the user, answer "none".
    """.trimIndent()
}

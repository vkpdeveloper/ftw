package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import com.vkpdeveloper.ftw.data.EnterKey
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.data.SearchType
import com.vkpdeveloper.ftw.finance.PendingMoneyTransaction
import com.vkpdeveloper.ftw.finance.SmsTransactionParser
import com.vkpdeveloper.ftw.logs.QuickLogEntry
import com.vkpdeveloper.ftw.logs.QuickLogParser

/** What Enter does in launch search. */
internal sealed interface EnterAction {
    data class LogSpend(val transaction: PendingMoneyTransaction) : EnterAction
    data class LogQuick(val entry: QuickLogEntry) : EnterAction
    data object NewChat : EnterAction
    data object OpenSingle : EnterAction
    data class AskAi(val prompt: String) : EnterAction
    data class OpenFirst(val result: SearchResult) : EnterAction
    data object WebSearch : EnterAction
    data object None : EnterAction
}

/**
 * With the smart action (the default): the first of log a spend, add a quick
 * log, start a chat, open the one result, ask Ponshi when nothing else
 * matched, search the web. A type turned off is skipped, so Enter falls
 * through to the next. A query that a calculator, currency, time zone or
 * date answer matched never logs a spend ("12 usd in inr" is not ₹12).
 *
 * [EnterKey.FIRST] opens the row nearest the field instead, and
 * [EnterKey.NOTHING] does nothing. In every mode a leading space means
 * "nothing smart": Enter does nothing (Settings > Search says so).
 */
internal fun enterAction(
    query: String,
    results: List<SearchResult>,
    off: Set<SearchType>,
    now: Long,
    key: EnterKey = EnterKey.SMART,
): EnterAction {
    if (query.isBlank() || query.startsWith(" ")) return EnterAction.None
    when (key) {
        EnterKey.NOTHING -> return EnterAction.None
        EnterKey.FIRST -> return results.firstOrNull()?.takeIf(::opensOnEnter)?.let { EnterAction.OpenFirst(it) } ?: EnterAction.None
        EnterKey.SMART -> Unit
    }
    if (SearchType.SPEND_ON_ENTER !in off && results.none(::isAnswer)) {
        SmsTransactionParser.parseManualSpend(query, now)?.let { return EnterAction.LogSpend(it) }
    }
    if (SearchType.QUICK_LOGS !in off) {
        QuickLogParser.parse(query)?.let { return EnterAction.LogQuick(it) }
    }
    if (results.any { it is SearchResult.ChatGptNewChat }) return EnterAction.NewChat
    if (singleAutoOpenTarget(results) != null) return EnterAction.OpenSingle
    // Nothing matched but the ask row: that is what Enter does.
    (results.singleOrNull() as? SearchResult.AskAi)?.takeIf { it.prompt.isNotBlank() }?.let { return EnterAction.AskAi(it.prompt) }
    if (SearchType.WEB_ON_ENTER !in off) return EnterAction.WebSearch
    return EnterAction.None
}

/**
 * The small "↵ …" label at the end of the search field: what Enter will do
 * right now, or null when it does nothing. [money] formats an amount in the
 * user's currency ("₹220").
 */
internal fun enterLabel(action: EnterAction, results: List<SearchResult>, money: (Double) -> String): String? = when (action) {
    is EnterAction.LogSpend -> "↵ Log ${money(action.transaction.amount)}"
    is EnterAction.LogQuick -> "↵ Log"
    EnterAction.NewChat -> "↵ New chat"
    EnterAction.OpenSingle -> singleAutoOpenTarget(results)?.let { "↵ Open ${it.label}" }
    is EnterAction.AskAi -> "↵ Ask Ponshi"
    is EnterAction.OpenFirst -> when (val result = action.result) {
        is SearchResult.Contact -> "↵ Call ${result.name}"
        is SearchResult.SystemCommand -> "↵ ${result.title}"
        is SearchResult.AppAction -> "↵ ${result.title}"
        is SearchResult.AskAi -> "↵ Ask Ponshi"
        else -> "↵ Open ${result.label}"
    }
    EnterAction.WebSearch -> "↵ Search the web"
    EnterAction.None -> null
}

/** Rows that "Open first result" can open with Enter. Anything else (a copy, a sheet) needs a tap. */
private fun opensOnEnter(result: SearchResult): Boolean = when (result) {
    is SearchResult.App,
    is SearchResult.Link,
    is SearchResult.Shortcut,
    is SearchResult.Contact,
    is SearchResult.Settings,
    is SearchResult.SystemCommand,
    is SearchResult.AppAction -> true
    is SearchResult.AskAi -> result.prompt.isNotBlank()
    else -> false
}

/** A smart answer shown in place of the list. */
private fun isAnswer(result: SearchResult): Boolean =
    result is SearchResult.Calculator || result is SearchResult.Currency ||
        result is SearchResult.TimeZone || result is SearchResult.DateMath

/**
 * Whether typing [query] may open the one result on its own. Text that Enter
 * would log (a spend or quick log) holds it back, but only while those are on
 * and Enter does the smart action.
 */
internal fun mayAutoOpen(query: String, off: Set<SearchType>, now: Long, key: EnterKey = EnterKey.SMART): Boolean {
    if (SearchType.AUTO_OPEN in off) return false
    if (query.isBlank() || query.startsWith(" ")) return false
    if (key == EnterKey.SMART && SearchType.SPEND_ON_ENTER !in off && SmsTransactionParser.parseManualSpend(query, now) != null) return false
    if (SearchType.QUICK_LOGS !in off &&
        (QuickLogParser.parse(query) != null || QuickLogParser.workoutSuggestions(query) != null)
    ) return false
    return true
}

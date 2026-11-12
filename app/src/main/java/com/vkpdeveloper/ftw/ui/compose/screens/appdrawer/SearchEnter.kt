package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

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
    data object WebSearch : EnterAction
    data object None : EnterAction
}

/**
 * The first of: log a spend, add a quick log, start a chat, open the one
 * result, search the web. A type turned off is skipped, so Enter falls
 * through to the next. A leading space means "nothing smart", as before.
 */
internal fun enterAction(query: String, results: List<SearchResult>, off: Set<SearchType>, now: Long): EnterAction {
    if (query.startsWith(" ")) return EnterAction.None
    if (SearchType.SPEND_ON_ENTER !in off) {
        SmsTransactionParser.parseManualSpend(query, now)?.let { return EnterAction.LogSpend(it) }
    }
    if (SearchType.QUICK_LOGS !in off) {
        QuickLogParser.parse(query)?.let { return EnterAction.LogQuick(it) }
    }
    if (results.any { it is SearchResult.ChatGptNewChat }) return EnterAction.NewChat
    if (singleAutoOpenTarget(results) != null) return EnterAction.OpenSingle
    if (query.isNotBlank() && SearchType.WEB_ON_ENTER !in off) return EnterAction.WebSearch
    return EnterAction.None
}

/**
 * Whether typing [query] may open the one result on its own. Text that Enter
 * would log (a spend or quick log) holds it back, but only while those are on.
 */
internal fun mayAutoOpen(query: String, off: Set<SearchType>, now: Long): Boolean {
    if (SearchType.AUTO_OPEN in off) return false
    if (query.isBlank() || query.startsWith(" ")) return false
    if (SearchType.SPEND_ON_ENTER !in off && SmsTransactionParser.parseManualSpend(query, now) != null) return false
    if (SearchType.QUICK_LOGS !in off &&
        (QuickLogParser.parse(query) != null || QuickLogParser.workoutSuggestions(query) != null)
    ) return false
    return true
}

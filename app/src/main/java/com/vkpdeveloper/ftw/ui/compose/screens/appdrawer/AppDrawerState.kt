package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserHandle
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.SearchType
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.helper.AppActionHelper
import com.vkpdeveloper.ftw.helper.Calculator
import com.vkpdeveloper.ftw.helper.CurrencyHelper
import com.vkpdeveloper.ftw.helper.DateMathHelper
import com.vkpdeveloper.ftw.helper.DayOfWeekHelper
import com.vkpdeveloper.ftw.helper.IndexedContact
import com.vkpdeveloper.ftw.links.LinkUrls
import com.vkpdeveloper.ftw.links.SavedLink
import com.vkpdeveloper.ftw.logs.QuickLogParser
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.PerfLog
import com.vkpdeveloper.ftw.helper.PhoneNumberHelper
import com.vkpdeveloper.ftw.helper.SearchMatcher
import com.vkpdeveloper.ftw.helper.SettingsHelper
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.helper.TimeZoneHelper
import com.vkpdeveloper.ftw.helper.dialableChars
import com.vkpdeveloper.ftw.ranker.UsageSnapshot
import com.vkpdeveloper.ftw.ranker.usageId
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcut
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

class AppDrawerState(
    private val context: Context,
    private val flag: Int,
) {
    private val prefs = Prefs(context)
    private val myUserHandle: UserHandle = Process.myUserHandle()

    var appsList: MutableList<AppModel> = mutableListOf()
    private var allContacts: List<IndexedContact> = emptyList()

    /**
     * What you open, faded to when the drawer opened. Read once per drawer
     * session: a launch closes the drawer, so it doesn't go stale while open.
     */
    @Volatile var usage: UsageSnapshot = UsageSnapshot.EMPTY

    /** Result ids listed first whenever they match. */
    @Volatile var pinned: Set<String> = emptySet()

    /** The empty drawer shows only the best few guesses (S12). */
    @Volatile var suggests: Boolean = false

    /**
     * Whether the one result left may open by itself while typing: false
     * when it only matched loosely (a typo, letters inside a word). Enter
     * still opens it. Published with the results it belongs to, so a slower,
     * older search can never set it for a newer one.
     */
    @Volatile private var autoOpenOk = true

    /** The query [searchResults] were worked out for; Enter acts only on these. */
    @Volatile var resultsQuery: String? = null
        private set

    /** Saved links, listed and searched alongside apps in the launch drawer. */
    var links: List<SavedLink> = emptyList()
        set(value) {
            field = value
            indexedLinks = value.map(::IndexedLink)
        }
    private var indexedLinks: List<IndexedLink> = emptyList()

    /** Shortcuts pinned to FTW, listed the same way. */
    var shortcuts: List<PinnedShortcut> = emptyList()
        set(value) {
            field = value
            indexedShortcuts = value.map(::IndexedShortcut)
        }
    private var indexedShortcuts: List<IndexedShortcut> = emptyList()

    /** Lazy, like [IndexedLink]. */
    private class IndexedShortcut(val shortcut: PinnedShortcut) {
        val label by lazy(LazyThreadSafetyMode.PUBLICATION) { SearchMatcher.Prepared(shortcut.label) }
    }

    var clipboardMode: Boolean = false
    var clipboardEntries: List<SearchResult.ClipboardItem> = emptyList()

    var subscriptionsMode: Boolean = false

    /**
     * Read from a file. Only a search that lists them waits for it, so their
     * row never arrives late and a lone app beside it never opens by itself.
     */
    var subscriptionItems: Deferred<List<SearchResult.SubscriptionItem>> = CompletableDeferred(emptyList())

    private val _searchResults = MutableStateFlow<List<SearchResult>>(emptyList())
    val searchResults: StateFlow<List<SearchResult>> = _searchResults

    private val _lastQuery = MutableStateFlow("")
    val lastQuery: StateFlow<String> = _lastQuery

    fun setAppList(apps: MutableList<AppModel>) {
        this.appsList = apps
    }

    fun setContacts(contacts: List<IndexedContact>) {
        this.allContacts = contacts
    }

    val currentResults: List<SearchResult> get() = _searchResults.value

    private var runs = 0
    private var shownRun = 0

    suspend fun filter(rawQuery: String) {
        _lastQuery.value = rawQuery
        val run = ++runs
        val off = prefs.searchTypesOff
        val filtered = withContext(Dispatchers.Default) {
            PerfLog.measure("drawer.filter") { performFiltering(rawQuery, off) }
        }
        // A letter and the contacts it asked for search the same query at once; the older run may finish last.
        if (_lastQuery.value == rawQuery && run > shownRun) {
            shownRun = run
            autoOpenOk = filtered.autoOpenOk
            resultsQuery = rawQuery
            _searchResults.value = filtered.results
        }
    }

    fun removeAt(position: Int) {
        val mutable = _searchResults.value.toMutableList()
        if (position in mutable.indices) {
            mutable.removeAt(position)
            _searchResults.value = mutable
        }
    }

    /**
     * Opens the one result left (an app, saved link, or pinned shortcut or
     * PWA); false when the query hasn't narrowed to one. [byEnter] opens it
     * even when it only matched loosely: Enter's label promised it.
     */
    fun launchSingleIfAvailable(
        appClickListener: (AppModel) -> Unit,
        linkClickListener: (SavedLink) -> Unit,
        shortcutClickListener: (PinnedShortcut) -> Unit,
        byEnter: Boolean = false,
    ): Boolean {
        if (!byEnter && !autoOpenOk) return false
        when (val single = singleAutoOpenTarget(_searchResults.value)) {
            is SearchResult.App -> appClickListener(
                AppModel(
                    appLabel = single.appLabel,
                    key = null,
                    appPackage = single.appPackage,
                    activityClassName = single.activityClassName,
                    isNew = false,
                    user = single.user
                )
            )
            is SearchResult.Link -> linkClickListener(single.link)
            is SearchResult.Shortcut -> shortcutClickListener(single.shortcut)
            else -> return false
        }
        return true
    }

    /** A result headed for ranking, with its text-match score already worked out. */
    private class Rankable(val result: SearchResult, val lexicalScore: Int, val sortKey: String)

    private class Filtered(val results: List<SearchResult>, val autoOpenOk: Boolean)

    private suspend fun performFiltering(rawQuery: String, off: Set<SearchType>): Filtered {
        var autoOpen = true
        val results = performFiltering(rawQuery, off) { autoOpen = it }
        return Filtered(results, autoOpen)
    }

    private suspend fun performFiltering(rawQuery: String, off: Set<SearchType>, setAutoOpen: (Boolean) -> Unit): List<SearchResult> {
        fun on(type: SearchType) = type !in off

        val query = rawQuery.trimStart()
        val preparedQuery = SearchMatcher.Prepared(query)

        if (clipboardMode) {
            val filtered = if (query.isBlank()) clipboardEntries
            else clipboardEntries.filter { textContains(it.text, query) }
            val results = mutableListOf<SearchResult>()
            results += SearchResult.ClipboardBack
            results += filtered
            return results
        }

        if (subscriptionsMode) {
            val items = subscriptionItems.await()
            val filtered = if (query.isBlank()) items
            else items.filter { textContains(it.name, query) }
            val results = mutableListOf<SearchResult>()
            results += SearchResult.SubscriptionsBack
            results += filtered
            return results
        }

        val blank = query.isBlank()
        val appResults = mutableListOf<Rankable>()
        val contactResults = mutableListOf<Rankable>()
        val smartResults = mutableListOf<SearchResult>()
        val settingsResults = mutableListOf<Rankable>()
        val systemCommandResults = mutableListOf<Rankable>()
        val appActionResults = mutableListOf<Rankable>()

        val index = AppIndex.indexByKey()
        appsList.forEach { app ->
            val indexed = index[AppIndex.keyOf(app)] ?: AppIndex.indexedAppFor(app)
            // The index may hold another label than this list; match on the list's, as
            // shown, and keep the app's own name findable when the two differ.
            val indexedApp = if (indexed.model.appLabel == app.appLabel) indexed else AppIndex.withLabel(indexed, app.appLabel)
            val label = indexedApp.label
            if (shouldHideAppFromLauncherSearch(app, label.normalized)) return@forEach
            // One alias-aware score filters and ranks, so an app found by its
            // alias keeps that tier instead of dropping below label matches.
            val score = if (blank) 0 else AppIndex.matchScore(indexedApp, preparedQuery)
            if (blank || score > 0) {
                appResults.add(
                    Rankable(
                        SearchResult.App(
                            appLabel = app.appLabel,
                            appPackage = app.appPackage,
                            activityClassName = app.activityClassName,
                            icon = null,
                            user = app.user
                        ),
                        lexicalScore = score,
                        sortKey = label.normalized,
                    )
                )
            }
        }
        currentCoroutineContext().ensureActive()

        val linkResults = if (flag == Constants.FLAG_LAUNCH_APP && on(SearchType.LINKS)) {
            indexedLinks.mapNotNull { link ->
                val score = if (blank) 0 else linkMatchScore(link, preparedQuery)
                if (blank || score > 0) Rankable(SearchResult.Link(link.link), score, link.name.normalized) else null
            }
        } else emptyList()
        val shortcutResults = if (flag == Constants.FLAG_LAUNCH_APP && on(SearchType.PINNED)) {
            indexedShortcuts.mapNotNull { shortcut ->
                val score = if (blank) 0 else SearchMatcher.nameScore(preparedQuery, shortcut.label)
                if (blank || score > 0) Rankable(SearchResult.Shortcut(shortcut.shortcut), score, shortcut.label.normalized) else null
            }
        } else emptyList()

        if (!blank) {
            if (on(SearchType.PEOPLE) && allContacts.isNotEmpty() && hasContactsPermission()) {
                // "call mom" looks for Mom, and ranks her by that: on the
                // whole query, verb included, she scored nothing and sank.
                val strippedQuery = stripContactVerb(query)
                val contactQuery = strippedQuery?.let { SearchMatcher.Prepared(it) } ?: preparedQuery
                val contactQueryDigits = numberQueryDigits(strippedQuery ?: query)
                val running = currentCoroutineContext()
                allContacts.forEach { contact ->
                    running.ensureActive()
                    val score = contactMatchScore(contact, contactQuery, contactQueryDigits)
                    if (score > 0) contactResults.add(Rankable(contact.contact, score, contact.name.normalized))
                }
            }
            currentCoroutineContext().ensureActive()

            if (on(SearchType.SETTINGS)) {
                // Ranked by the score that found them, keywords included: by label alone,
                // "hotspot" scored nothing for Network & Internet and sank to the bottom.
                SettingsHelper.searchSettingsScored(context, query).take(3).mapTo(settingsResults) { (item, score) ->
                    rankable(SearchResult.Settings(item.label, item.intent, item.place), score)
                }
            }

            if (on(SearchType.CALCULATOR)) Calculator.evaluate(query)?.let { smartResults.add(it) }
            if (on(SearchType.CURRENCY)) CurrencyHelper.parseAndConvert(query, context)?.let { smartResults.add(it) }
            if (on(SearchType.TIME_ZONES)) TimeZoneHelper.parseAndConvert(query)?.let { smartResults.add(it) }
            if (on(SearchType.DATES)) {
                DateMathHelper.evaluate(query)?.let { smartResults.add(it) }
                DayOfWeekHelper.evaluate(query)?.let { smartResults.add(it) }
            }
            if (flag == Constants.FLAG_LAUNCH_APP && on(SearchType.QUICK_LOGS)) {
                val workoutSuggestions = QuickLogParser.workoutSuggestions(query)
                if (workoutSuggestions != null) {
                    val (reps, exercises) = workoutSuggestions
                    exercises.forEach { ex ->
                        smartResults.add(SearchResult.WorkoutSuggestion(ex, "did $reps $ex "))
                    }
                } else {
                    QuickLogParser.parse(query)?.let { entry ->
                        smartResults.add(
                            SearchResult.QuickLog(
                                kind = entry.kind,
                                value = entry.value,
                                note = entry.note,
                                preview = entry.preview,
                                exercise = entry.exercise,
                            )
                        )
                    }
                }
            }

            if (flag == Constants.FLAG_LAUNCH_APP) {
                if (on(SearchType.CONTROLS)) {
                    SystemCommandHelper.searchScored(context, query).mapTo(systemCommandResults) { (command, score) -> rankable(command, score) }
                }
                val installed = appsList.mapTo(mutableSetOf()) { it.appPackage }
                AppActionHelper.searchScored(context, query, installed).mapTo(appActionResults) { (action, score) -> rankable(action, score) }
            }
        }
        currentCoroutineContext().ensureActive()

        // A smart answer (calculator, currency, ...) replaces the ranked list,
        // so ranking is skipped outright when one matched.
        val ranked = if (smartResults.isNotEmpty()) emptyList() else if (blank && suggests && flag == Constants.FLAG_LAUNCH_APP) {
            suggestions(appResults + linkResults + shortcutResults)
        } else {
            val allRankable = mutableListOf<Rankable>()
            allRankable.addAll(appActionResults)
            allRankable.addAll(systemCommandResults)
            allRankable.addAll(appResults)
            allRankable.addAll(linkResults)
            allRankable.addAll(shortcutResults)
            allRankable.addAll(contactResults)
            allRankable.addAll(settingsResults)
            // Guesses (a name that only sounds like the query, two typos) show only when nothing really matched.
            val listed = SearchMatcher.dropLooseIfAnyStrong(allRankable) { it.lexicalScore }
            listed.singleOrNull()?.let { only -> setAutoOpen(opensWhileTyping(only, query)) }
            rankResults(listed, query)
        }

        val clipboardEntryHit = flag == Constants.FLAG_LAUNCH_APP &&
            on(SearchType.CLIPBOARD) &&
            query.isNotBlank() &&
            matchesClipboardTrigger(query)

        val chatGptHit = flag == Constants.FLAG_LAUNCH_APP &&
            prefs.chatGptEnabled &&
            on(SearchType.AI_CHATS) &&
            query.isNotBlank() &&
            matchesChatGptTrigger(query, prefs.chatGptBotName)

        val chatGptHistoryHit = flag == Constants.FLAG_LAUNCH_APP &&
            prefs.chatGptEnabled &&
            on(SearchType.AI_CHATS) &&
            query.isNotBlank() &&
            matchesChatGptHistoryTrigger(query)

        // "Ask Ponshi" is always there while AI is on: first in the empty
        // search, last under anything typed. Not beside a chat row or a smart
        // answer, which already say what the query is.
        val askAi = flag == Constants.FLAG_LAUNCH_APP &&
            prefs.chatGptEnabled &&
            on(SearchType.AI_CHATS) &&
            (blank || (!chatGptHit && !chatGptHistoryHit && smartResults.isEmpty()))


        val subscriptionsHit = flag == Constants.FLAG_LAUNCH_APP &&
            on(SearchType.SUBSCRIPTIONS) &&
            query.isNotBlank() &&
            matchesSubscriptionsTrigger(query) &&
            subscriptionItems.await().isNotEmpty()

        // Phone-number detection: when the query is a dialable number (with or
        // without a country code), surface Call + WhatsApp actions at the very
        // top. Gated to the launcher drawer and skipped when a deterministic
        // smart answer (calc/currency/etc.) already matched so "100-50" style
        // expressions never masquerade as numbers.
        val detectedPhone = if (flag == Constants.FLAG_LAUNCH_APP && on(SearchType.PHONE_NUMBERS) && query.isNotBlank() && smartResults.isEmpty()) {
            PhoneNumberHelper.detect(query, context)
        } else null

        val offerSaveLink = flag == Constants.FLAG_LAUNCH_APP &&
            on(SearchType.SAVE_LINK) &&
            LinkUrls.isUrl(query) &&
            links.none { LinkUrls.same(it.url, query) }

        val results = mutableListOf<SearchResult>()
        if (askAi && blank) {
            results += SearchResult.AskAi("")
        }
        if (offerSaveLink) {
            results += SearchResult.SaveLink(LinkUrls.normalize(query))
        }
        if (detectedPhone != null) {
            results += SearchResult.PhoneCall(detectedPhone.e164, detectedPhone.display)
            results += SearchResult.WhatsApp(detectedPhone.e164, detectedPhone.display)
        }
        if (chatGptHit) {
            results += SearchResult.ChatGptNewChat
        }
        if (chatGptHistoryHit) {
            results += SearchResult.ChatGptHistory
        }
        if (clipboardEntryHit) {
            results += SearchResult.ClipboardHistory(count = clipboardEntries.size)
        }
        if (subscriptionsHit) {
            results += SearchResult.SubscriptionsList(count = subscriptionItems.await().size)
        }
        if (smartResults.isNotEmpty()) {
            results.addAll(smartResults)
        } else {
            results.addAll(ranked)
        }
        if (askAi && !blank && detectedPhone == null) {
            results += SearchResult.AskAi(query.trim())
        }

        return results
    }

    private fun rankable(result: SearchResult, lexicalScore: Int) =
        Rankable(result, lexicalScore, SearchMatcher.normalize(result.label))

    /**
     * The one result left opens by itself only on a confident match: a name,
     * word or initials start, an alias, or what this query has opened before.
     * Letters found inside a word ("ube" in YouTube) or a typo wait for Enter,
     * since the next letter typed may well have meant something else.
     */
    private fun opensWhileTyping(only: Rankable, query: String): Boolean =
        only.lexicalScore >= AUTO_OPEN_MIN ||
            only.result.usageId()?.let { usage.learnedTop(query, it) } == true

    /**
     * Match tiers stay in charge and usage orders inside a tier (see
     * UsageSnapshot.order). A pinned result goes above every tier; on a full
     * tie, personal apps and links come before work-profile ones.
     */
    private fun rankResults(items: List<Rankable>, query: String): List<SearchResult> {
        if (items.isEmpty()) return emptyList()
        val pins = pinned
        val ids = items.associateWith { it.result.usageId() }
        val tieBreak = compareBy<Rankable> { if (isPersonal(it.result)) 0 else 1 }.thenBy { it.sortKey }
        return usage.order(items, query, { ids[it] }, { item ->
            if (ids[item] in pins) PINNED_TIER + item.lexicalScore else item.lexicalScore
        }, tieBreak).map { it.result }
    }

    /** The few things you are most likely to open now, best first; everything when nothing is learned yet. */
    private fun suggestions(listed: List<Rankable>): List<SearchResult> {
        val byId = LinkedHashMap<String, SearchResult>()
        listed.forEach { item -> item.result.usageId()?.let { byId.putIfAbsent(it, item.result) } }
        if (hasContactsPermission()) {
            allContacts.forEach { byId.putIfAbsent(it.contact.usageId() ?: return@forEach, it.contact) }
        }
        val pins = byId.keys.filter { it in pinned }
        val best = (pins + usage.best(byId.keys - pins.toSet(), SUGGESTIONS)).take(SUGGESTIONS)
        if (best.isEmpty()) return rankResults(listed, "")
        return best.mapNotNull(byId::get)
    }

    private fun isPersonal(result: SearchResult): Boolean = when (result) {
        is SearchResult.App -> result.user == myUserHandle
        is SearchResult.Shortcut -> result.shortcut.user == myUserHandle
        is SearchResult.Link -> true
        else -> false
    }

    private fun matchesClipboardTrigger(query: String): Boolean {
        val q = query.trim().lowercase().removePrefix("/")
        if (q.isBlank()) return false
        val triggers = listOf("clipboard", "clip", "clipboard history")
        return triggers.any { it == q || it.startsWith(q) && q.length >= 4 }
    }


    private fun matchesChatGptHistoryTrigger(query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.length < 3) return false
        val phrases = listOf("history", "chats")
        return phrases.any { it == q || it.startsWith(q) }
    }

    private fun matchesSubscriptionsTrigger(query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isBlank()) return false
        val triggers = listOf("subscriptions", "subscription", "subs")
        return triggers.any { it == q || it.startsWith(q) && q.length >= 4 }
    }

    private fun hasContactsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun shouldHideAppFromLauncherSearch(app: AppModel, normalizedLabel: String): Boolean {
        if (flag != Constants.FLAG_LAUNCH_APP) return false
        if (normalizedLabel != "settings" && normalizedLabel != "system settings") return false
        val normalizedPackage = app.appPackage.lowercase()
        val normalizedActivity = app.activityClassName?.lowercase().orEmpty()
        return normalizedPackage.contains("settings") || normalizedActivity.contains("settings")
    }

    private fun contactMatchScore(contact: IndexedContact, query: SearchMatcher.Prepared, queryDigits: String): Int =
        maxOf(
            SearchMatcher.matchScore(query, contact.name),
            phoneMatchScore(contact.phoneDigits, queryDigits)
        )

    private fun phoneMatchScore(normalizedPhoneNumber: String, normalizedQuery: String): Int {
        if (normalizedQuery.isBlank()) return 0
        return when {
            normalizedPhoneNumber == normalizedQuery -> 100
            normalizedPhoneNumber.startsWith(normalizedQuery) -> 95
            normalizedPhoneNumber.contains(normalizedQuery) -> 72
            else -> 0
        }
    }

    private val contactVerbs = listOf("call", "phone", "dial", "text", "msg", "message", "sms", "ring")

    private fun stripContactVerb(query: String): String? {
        val q = query.trim()
        val spaceIdx = q.indexOf(' ')
        if (spaceIdx <= 0) return null
        val verb = q.substring(0, spaceIdx).lowercase()
        if (verb !in contactVerbs) return null
        val remainder = q.substring(spaceIdx + 1).trim()
        return remainder.ifBlank { null }
    }

    private companion object {
        /** Above every match tier and above a learned prefix. */
        const val PINNED_TIER = 2000
        const val AUTO_OPEN_MIN = 84
        const val SUGGESTIONS = 4
    }
}

private val numberLike = Regex("[0-9+()\\-.\\s]+")

/**
 * The digits of a query that is a phone number or part of one, else "". A
 * name with a digit ("zee5", "5g settings") must not list every contact
 * whose number holds a 5, and one or two digits match half the address book.
 */
internal fun numberQueryDigits(query: String): String {
    val q = query.trim()
    if (!numberLike.matches(q)) return ""
    val digits = dialableChars(q)
    return if (digits.count { it.isDigit() } >= MIN_NUMBER_DIGITS) digits else ""
}

private const val MIN_NUMBER_DIGITS = 3

/** Clipboard and subscription lists: [text] holds [query], accents, case and spacing aside. */
internal fun textContains(text: String, query: String): Boolean {
    if (text.contains(query.trim(), ignoreCase = true)) return true
    val q = SearchMatcher.compact(query)
    return q.isNotEmpty() && SearchMatcher.compact(text).contains(q)
}

/**
 * Prefix-matches "new chat", so "ne", "new", "new c" surface the chat row.
 * "ai", "chat" and the bot's name match whole (C37): the row also stops a
 * single app (Gmail for "ai") from opening on its own. "chatgpt" and "gpt"
 * stay app search.
 */
internal fun matchesChatGptTrigger(query: String, botName: String): Boolean {
    val q = query.trim().lowercase()
    if (q.length < 2) return false
    if (q == "ai" || q == "chat" || q == botName.trim().lowercase()) return true
    return listOf("new chat", "newchat").any { it.startsWith(q) }
}

/**
 * A saved link with its texts normalized once, not per keystroke. Lazy, so
 * the first search works them out on its own thread: links are set on main.
 */
internal class IndexedLink(val link: SavedLink) {
    val name by lazy(LazyThreadSafetyMode.PUBLICATION) { SearchMatcher.Prepared(link.name) }
    val host by lazy(LazyThreadSafetyMode.PUBLICATION) { SearchMatcher.Prepared(LinkUrls.host(link.url)) }
    val address by lazy(LazyThreadSafetyMode.PUBLICATION) { SearchMatcher.compact(link.url.substringAfter("://")) }
}

/**
 * A link matches by name, by domain ("github", "github.com"), or, for
 * longer queries, by any part of its address. A domain match sits a tier
 * below names, so "g" lists Gmail above a github.com link, unless the whole
 * domain was typed.
 */
internal fun linkMatchScore(link: IndexedLink, query: SearchMatcher.Prepared): Int {
    val compactQuery = query.compact
    val inAddress = compactQuery.length >= 4 && link.address.contains(compactQuery)
    val host = SearchMatcher.matchScore(query, link.host)
    return maxOf(
        SearchMatcher.nameScore(query, link.name),
        if (host == 100) host else minOf(host, LINK_ADDRESS_SCORE),
        if (inAddress) 72 else 0,
    )
}

private const val LINK_ADDRESS_SCORE = 84

/**
 * The result a query opens on its own: the only one left, when it is an app,
 * saved link, or pinned shortcut or PWA. The "Ask Ponshi" row under it
 * doesn't count.
 */
internal fun singleAutoOpenTarget(results: List<SearchResult>): SearchResult? =
    results.filterNot { it is SearchResult.AskAi }.singleOrNull()?.takeIf {
        it is SearchResult.App || it is SearchResult.Link || it is SearchResult.Shortcut
    }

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
import com.vkpdeveloper.ftw.links.LinkController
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
import com.vkpdeveloper.ftw.ranker.DrawerItem
import com.vkpdeveloper.ftw.ranker.FeatureExtractor
import com.vkpdeveloper.ftw.ranker.NeuralRanker
import com.vkpdeveloper.ftw.ranker.SmartType
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.exp

class AppDrawerState(
    private val context: Context,
    private val flag: Int,
) {
    private val prefs = Prefs(context)
    private val myUserHandle: UserHandle = Process.myUserHandle()

    var appsList: MutableList<AppModel> = mutableListOf()
    private var allContacts: List<IndexedContact> = emptyList()

    /** A contact with its name and number normalized once, not per keystroke. */
    private class IndexedContact(val contact: SearchResult.Contact) {
        val name = SearchMatcher.Prepared(contact.name)
        val phoneDigits = dialableChars(contact.phoneNumber)
    }

    // Usage numbers for ranking, read from Prefs once per drawer session
    // rather than per item per keystroke. A launch closes the drawer, so they
    // don't go stale while it is open.
    private val openCounts = ConcurrentHashMap<String, Int>()
    private val timeAffinity = ConcurrentHashMap<String, Float>()
    @Volatile private var timeAffinityBucket = -1
    @Volatile private var cachedMaxOpenCount: Int? = null

    /** Saved links, listed and searched alongside apps in the launch drawer. */
    var links: List<SavedLink> = emptyList()

    /** Shortcuts pinned to FTW, listed the same way. */
    var shortcuts: List<PinnedShortcut> = emptyList()

    var neuralRanker: NeuralRanker? = null
    var selectionCount: Int = 0
    var featureExtractorFactory: (() -> FeatureExtractor)? = null

    // Context signals for boosting
    var isCharging: Boolean = false
    var lastOpenedApp: String? = null

    var clipboardMode: Boolean = false
    var clipboardEntries: List<SearchResult.ClipboardItem> = emptyList()

    var subscriptionsMode: Boolean = false
    var subscriptionItems: List<SearchResult.SubscriptionItem> = emptyList()

    private val _searchResults = MutableStateFlow<List<SearchResult>>(emptyList())
    val searchResults: StateFlow<List<SearchResult>> = _searchResults

    private val _lastQuery = MutableStateFlow("")
    val lastQuery: StateFlow<String> = _lastQuery

    /**
     * True when the query reads as something to ask the AI. The search bar's
     * close button becomes send while this holds.
     */
    private val _aiPromptReady = MutableStateFlow(false)
    val aiPromptReady: StateFlow<Boolean> = _aiPromptReady

    fun setAppList(apps: MutableList<AppModel>) {
        this.appsList = apps
        cachedMaxOpenCount = null
    }

    fun setContacts(contacts: List<SearchResult.Contact>) {
        this.allContacts = contacts.map(::IndexedContact)
    }

    fun openCount(key: String): Int = openCounts.getOrPut(key) { prefs.getAppOpenCount(key) }

    /** Most opens of any listed app, at least 1 for an empty list. */
    val maxOpenCount: Int
        get() = cachedMaxOpenCount
            ?: (appsList.maxOfOrNull { openCount(it.appPackage) } ?: 1).also { cachedMaxOpenCount = it }

    private fun timeBucketAffinity(packageName: String, bucket: Int): Float {
        if (timeAffinityBucket != bucket) {
            timeAffinity.clear()
            timeAffinityBucket = bucket
        }
        return timeAffinity.getOrPut(packageName) { prefs.getTimeBucketAffinity(packageName, bucket) }
    }

    val currentResults: List<SearchResult> get() = _searchResults.value

    suspend fun filter(rawQuery: String) {
        _lastQuery.value = rawQuery
        val off = prefs.searchTypesOff
        val results = withContext(Dispatchers.Default) {
            PerfLog.measure("drawer.filter") { performFiltering(rawQuery, off) }
        }
        if (_lastQuery.value == rawQuery) {
            _searchResults.value = results
            // Questions always qualify; anything else only when nothing in
            // the drawer matched it.
            _aiPromptReady.value = flag == Constants.FLAG_LAUNCH_APP &&
                prefs.chatGptEnabled &&
                SearchType.AI_CHATS !in off &&
                !clipboardMode &&
                !subscriptionsMode &&
                rawQuery.isNotBlank() &&
                !rawQuery.startsWith(" ") &&
                results.none { it is SearchResult.Calculator || it is SearchResult.Currency || it is SearchResult.TimeZone || it is SearchResult.DateMath } &&
                (DrawerQueryClassifier.isConversationalPrompt(rawQuery) || results.isEmpty())
        }
    }

    fun removeAt(position: Int) {
        val mutable = _searchResults.value.toMutableList()
        if (position in mutable.indices) {
            mutable.removeAt(position)
            _searchResults.value = mutable
        }
    }

    /** Opens the one result left (an app, saved link, or pinned shortcut or PWA); false when the query hasn't narrowed to one. */
    fun launchSingleIfAvailable(
        appClickListener: (AppModel) -> Unit,
        linkClickListener: (SavedLink) -> Unit,
        shortcutClickListener: (PinnedShortcut) -> Unit,
    ): Boolean {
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

    private suspend fun performFiltering(rawQuery: String, off: Set<SearchType>): List<SearchResult> {
        fun on(type: SearchType) = type !in off

        val query = rawQuery.trimStart()
        val preparedQuery = SearchMatcher.Prepared(query)

        if (clipboardMode) {
            val q = query.lowercase()
            val filtered = if (q.isBlank()) clipboardEntries
            else clipboardEntries.filter { it.text.lowercase().contains(q) }
            val results = mutableListOf<SearchResult>()
            results += SearchResult.ClipboardBack
            results += filtered
            return results
        }

        if (subscriptionsMode) {
            val q = query.lowercase()
            val filtered = if (q.isBlank()) subscriptionItems
            else subscriptionItems.filter { it.name.lowercase().contains(q) }
            val results = mutableListOf<SearchResult>()
            results += SearchResult.SubscriptionsBack
            results += filtered
            return results
        }

        val blank = query.isBlank()
        val appResults = mutableListOf<Rankable>()
        val contactResults = mutableListOf<Rankable>()
        val smartResults = mutableListOf<SearchResult>()
        val settingsResults = mutableListOf<SearchResult>()
        val systemCommandResults = mutableListOf<SearchResult.SystemCommand>()
        val appActionResults = mutableListOf<SearchResult.AppAction>()

        val index = AppIndex.indexByKey()
        appsList.forEach { app ->
            val indexedApp = index[AppIndex.keyOf(app)] ?: AppIndex.indexedAppFor(app)
            // The index may hold a newer label than this list; rank on the list's, as shown.
            val label = if (indexedApp.model.appLabel == app.appLabel) indexedApp.label else SearchMatcher.Prepared(app.appLabel)
            if (shouldHideAppFromLauncherSearch(app, label.normalized)) return@forEach
            if (blank || AppIndex.matchScore(indexedApp, preparedQuery) > 0) {
                appResults.add(
                    Rankable(
                        SearchResult.App(
                            appLabel = app.appLabel,
                            appPackage = app.appPackage,
                            activityClassName = app.activityClassName,
                            icon = null,
                            user = app.user
                        ),
                        lexicalScore = if (blank) 0 else SearchMatcher.matchScore(preparedQuery, label),
                        sortKey = label.normalized,
                    )
                )
            }
        }
        currentCoroutineContext().ensureActive()

        val linkResults = if (flag == Constants.FLAG_LAUNCH_APP && on(SearchType.LINKS)) {
            links.mapNotNull { link ->
                val score = if (blank) 0 else linkMatchScore(link, preparedQuery)
                if (blank || score > 0) rankable(SearchResult.Link(link), score) else null
            }
        } else emptyList()
        val shortcutResults = if (flag == Constants.FLAG_LAUNCH_APP && on(SearchType.PINNED)) {
            shortcuts.mapNotNull { shortcut ->
                val score = if (blank) 0 else SearchMatcher.matchScore(preparedQuery, SearchMatcher.Prepared(shortcut.label))
                if (blank || score > 0) rankable(SearchResult.Shortcut(shortcut), score) else null
            }
        } else emptyList()

        if (!blank) {
            if (on(SearchType.PEOPLE) && allContacts.isNotEmpty() && hasContactsPermission()) {
                val strippedQuery = stripContactVerb(query)
                val contactQuery = strippedQuery?.let { SearchMatcher.Prepared(it) } ?: preparedQuery
                val contactQueryDigits = dialableChars(strippedQuery ?: query)
                val queryDigits = dialableChars(query)
                allContacts.forEach { contact ->
                    if (contactMatchScore(contact, contactQuery, contactQueryDigits) > 0) {
                        // Ranked on the whole query, verb included, as before.
                        val score = if (strippedQuery == null) contactMatchScore(contact, contactQuery, contactQueryDigits)
                        else contactMatchScore(contact, preparedQuery, queryDigits)
                        contactResults.add(Rankable(contact.contact, score, contact.name.normalized))
                    }
                }
            }
            currentCoroutineContext().ensureActive()

            if (on(SearchType.SETTINGS)) {
                val filteredSettings = SettingsHelper.searchSettings(context, query)
                settingsResults.addAll(filteredSettings.take(3).map { settingsItem ->
                    SearchResult.Settings(settingsItem.label, settingsItem.intent, settingsItem.place)
                })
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
                if (on(SearchType.CONTROLS)) systemCommandResults.addAll(SystemCommandHelper.search(context, query))
                val installed = appsList.mapTo(mutableSetOf()) { it.appPackage }
                appActionResults.addAll(AppActionHelper.search(context, query, installed))
            }
        }
        currentCoroutineContext().ensureActive()

        // A smart answer (calculator, currency, ...) replaces the ranked list,
        // so ranking is skipped outright when one matched.
        val ranked = if (smartResults.isNotEmpty()) emptyList() else {
            val allRankable = mutableListOf<Rankable>()
            appActionResults.mapTo(allRankable) { rankable(it, if (blank) 0 else SearchMatcher.matchScore(preparedQuery, SearchMatcher.Prepared(it.title))) }
            systemCommandResults.mapTo(allRankable) { rankable(it, if (blank) 0 else SearchMatcher.matchScore(preparedQuery, SearchMatcher.Prepared(it.title))) }
            allRankable.addAll(appResults)
            allRankable.addAll(linkResults)
            allRankable.addAll(shortcutResults)
            allRankable.addAll(contactResults)
            settingsResults.mapTo(allRankable) { rankable(it, if (blank) 0 else SearchMatcher.matchScore(preparedQuery, SearchMatcher.Prepared(it.label))) }
            rankResults(allRankable, query)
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


        val subscriptionsHit = flag == Constants.FLAG_LAUNCH_APP &&
            on(SearchType.SUBSCRIPTIONS) &&
            query.isNotBlank() &&
            subscriptionItems.isNotEmpty() &&
            matchesSubscriptionsTrigger(query)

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
            results += SearchResult.SubscriptionsList(count = subscriptionItems.size)
        }
        if (smartResults.isNotEmpty()) {
            results.addAll(smartResults)
        } else {
            results.addAll(ranked)
        }

        return results
    }

    private fun rankable(result: SearchResult, lexicalScore: Int) =
        Rankable(result, lexicalScore, SearchMatcher.normalize(result.label))

    private fun rankResults(items: List<Rankable>, query: String): List<SearchResult> {
        if (items.isEmpty()) return emptyList()

        // The model only counts from 20 selections on (see behavioralScore).
        val ranker = neuralRanker?.takeIf { selectionCount >= 20 }
        val factory = featureExtractorFactory
        val maxCount = maxOpenCount
        val extractor = if (ranker != null && factory != null) factory() else null
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)

        val scored = items.map { item ->
            val sr = item.result
            val lexicalScore = item.lexicalScore
            val frecency = when (sr) {
                is SearchResult.App -> openCount(sr.appPackage).toFloat() / maxCount.coerceAtLeast(1)
                is SearchResult.Link -> openCount(LinkController.essentialKey(sr.link.id)).toFloat() / maxCount.coerceAtLeast(1)
                is SearchResult.Shortcut -> openCount(sr.shortcut.key).toFloat() / maxCount.coerceAtLeast(1)
                else -> 0f
            }
            val di = if (extractor != null) toDrawerItem(sr) else null
            val modelScore = if (ranker != null && extractor != null && di != null) {
                try {
                    sigmoid(ranker.score(extractor.extract(di, query)))
                } catch (_: Exception) {
                    0f
                }
            } else {
                0f
            }
            val behavioralScore = when {
                selectionCount < 20 -> frecency
                selectionCount < 50 -> 0.7f * frecency + 0.3f * modelScore
                else -> 0.4f * frecency + 0.6f * modelScore
            }
            // Context boost: time-of-day affinity from stored per-bucket counts
            val contextBoost = if (sr is SearchResult.App) {
                val bucket = hour / 6 // 0=night, 1=morning, 2=afternoon, 3=evening
                timeBucketAffinity(sr.appPackage, bucket)
            } else 0f

            // Work-profile apps and shortcuts sit just below personal ones and links on ties.
            val personal = (sr is SearchResult.App && sr.user == myUserHandle) ||
                (sr is SearchResult.Shortcut && sr.shortcut.user == myUserHandle) ||
                sr is SearchResult.Link
            val finalScore = lexicalScore * 100f + behavioralScore * 10f + contextBoost * 2f +
                if (personal) 0.1f else 0f
            Pair(item, finalScore)
        }

        return scored.sortedWith(
            compareByDescending<Pair<Rankable, Float>> { it.second }
                .thenBy { it.first.sortKey }
        ).map { it.first.result }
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

    private fun toDrawerItem(sr: SearchResult): DrawerItem? = when (sr) {
        is SearchResult.App -> DrawerItem.App(
            packageName = sr.appPackage,
            appLabel = sr.appLabel,
            isWorkProfile = sr.user != myUserHandle
        )
        is SearchResult.Contact -> DrawerItem.Contact(
            phoneNumber = sr.phoneNumber,
            name = sr.name
        )
        is SearchResult.SystemCommand -> DrawerItem.SmartResult(
            type = SmartType.COMMAND,
            query = _lastQuery.value,
            displayText = sr.title
        )
        is SearchResult.Settings -> DrawerItem.SmartResult(
            type = SmartType.SETTINGS,
            query = _lastQuery.value,
            displayText = sr.settingsLabel
        )
        is SearchResult.AppAction -> DrawerItem.SmartResult(
            type = SmartType.APP_ACTION,
            query = _lastQuery.value,
            displayText = sr.title
        )
        else -> null
    }

    /**
     * A link matches by name, by domain ("github", "github.com"), or, for
     * longer queries, by any part of its address.
     */
    private fun linkMatchScore(link: SavedLink, query: SearchMatcher.Prepared): Int {
        val compactQuery = query.compact
        val inAddress = compactQuery.length >= 4 &&
            SearchMatcher.compact(link.url.substringAfter("://")).contains(compactQuery)
        return maxOf(
            SearchMatcher.matchScore(query, SearchMatcher.Prepared(link.name)),
            SearchMatcher.matchScore(query, SearchMatcher.Prepared(LinkUrls.host(link.url))),
            if (inAddress) 72 else 0,
        )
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

    private fun sigmoid(value: Float): Float =
        (1f / (1f + exp(-value.toDouble()))).toFloat()
}

private fun dialableChars(value: String): String = value.filter { it.isDigit() || it == '+' }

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

/** The result a query opens on its own: the only one left, when it is an app, saved link, or pinned shortcut or PWA. */
internal fun singleAutoOpenTarget(results: List<SearchResult>): SearchResult? =
    results.singleOrNull()?.takeIf {
        it is SearchResult.App || it is SearchResult.Link || it is SearchResult.Shortcut
    }

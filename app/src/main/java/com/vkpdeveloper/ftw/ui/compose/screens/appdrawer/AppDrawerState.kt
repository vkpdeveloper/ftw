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
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.actions.DrawerActionGrammar
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.actions.DrawerActions
import com.vkpdeveloper.ftw.actions.SavedPlaces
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.math.exp

class AppDrawerState(
    private val context: Context,
    private val flag: Int,
) {
    private val prefs = Prefs(context)
    private val myUserHandle: UserHandle = Process.myUserHandle()

    var appsList: MutableList<AppModel> = mutableListOf()
    private var allContacts: List<SearchResult.Contact> = emptyList()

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
    }

    fun setContacts(contacts: List<SearchResult.Contact>) {
        this.allContacts = contacts
    }

    val currentResults: List<SearchResult> get() = _searchResults.value

    suspend fun filter(rawQuery: String) {
        _lastQuery.value = rawQuery
        if (AiGate.isOn(context) && DrawerActionGrammar.parse(rawQuery) != null) SavedPlaces.refresh(context)
        val results = withContext(Dispatchers.Default) {
            PerfLog.measure("drawer.filter") { performFiltering(rawQuery) }
        }.let { found -> found + indexRows(rawQuery).filterNot { it in found } }
        if (_lastQuery.value == rawQuery) {
            _searchResults.value = results
            // Questions always qualify; anything else only when nothing in
            // the drawer matched it.
            _aiPromptReady.value = flag == Constants.FLAG_LAUNCH_APP &&
                prefs.chatGptEnabled &&
                !clipboardMode &&
                !subscriptionsMode &&
                rawQuery.isNotBlank() &&
                !rawQuery.startsWith(" ") &&
                results.none { it is SearchResult.Calculator || it is SearchResult.Currency || it is SearchResult.TimeZone || it is SearchResult.DateMath } &&
                (DrawerQueryClassifier.isConversationalPrompt(rawQuery) || results.isEmpty())
        }
    }

    /**
     * Saved links found by what their page is about (N70), screenshots
     * found by their words (N69) and what notifications said (N28), after
     * everything else. AI on only.
     */
    private suspend fun indexRows(rawQuery: String): List<SearchResult> {
        val query = rawQuery.trim()
        if (flag != Constants.FLAG_LAUNCH_APP || clipboardMode || subscriptionsMode || query.length < 3 || !AiGate.isOn(context)) return emptyList()
        val hits = com.vkpdeveloper.ftw.index.PersonalIndex.search(
            context,
            query,
            setOf(com.vkpdeveloper.ftw.index.IndexSource.LINK, com.vkpdeveloper.ftw.index.IndexSource.SCREENSHOT),
            limit = 4,
        )
        return hits.mapNotNull { hit ->
            when (hit.doc.source) {
                com.vkpdeveloper.ftw.index.IndexSource.LINK.id -> LinkController.find(context, hit.doc.ref)?.let { SearchResult.Link(it) }
                else -> SearchResult.AppAction(
                    com.vkpdeveloper.ftw.index.IndexText.snippet(hit.doc.body, com.vkpdeveloper.ftw.index.IndexText.terms(query), width = 60),
                    "From your screenshots, ${hit.doc.title}",
                    context.packageName,
                    com.vkpdeveloper.ftw.index.ScreenshotSearch.viewIntent(context, hit.doc.ref),
                    SearchResult.AppAction.Source.DEEPLINK,
                )
            }
        } + com.vkpdeveloper.ftw.ai.answer.PhoneSearch.notifications(context, query)
    }

    fun removeAt(position: Int) {
        val mutable = _searchResults.value.toMutableList()
        if (position in mutable.indices) {
            mutable.removeAt(position)
            _searchResults.value = mutable
        }
    }

    fun launchSingleAppIfAvailable(appClickListener: (AppModel) -> Unit): Boolean {
        val results = _searchResults.value
        if (results.size != 1) return false
        val singleApp = results[0] as? SearchResult.App ?: return false
        appClickListener(
            AppModel(
                appLabel = singleApp.appLabel,
                key = null,
                appPackage = singleApp.appPackage,
                activityClassName = singleApp.activityClassName,
                isNew = false,
                user = singleApp.user
            )
        )
        return true
    }

    private fun performFiltering(rawQuery: String): List<SearchResult> {
        val query = rawQuery.trimStart()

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

        val appResults = mutableListOf<SearchResult.App>()
        val contactResults = mutableListOf<SearchResult.Contact>()
        val smartResults = mutableListOf<SearchResult>()
        val settingsResults = mutableListOf<SearchResult>()
        val systemCommandResults = mutableListOf<SearchResult.SystemCommand>()
        val appActionResults = mutableListOf<SearchResult.AppAction>()

        appsList.forEach { app ->
            if (shouldHideAppFromLauncherSearch(app)) return@forEach
            val indexedApp = indexedAppFor(app)
            if (query.isBlank() || AppIndex.matchScore(indexedApp, query) > 0) {
                appResults.add(
                    SearchResult.App(
                        appLabel = app.appLabel,
                        appPackage = app.appPackage,
                        activityClassName = app.activityClassName,
                        icon = null,
                        user = app.user
                    )
                )
            }
        }

        val linkResults = if (flag == Constants.FLAG_LAUNCH_APP) {
            links.filter { query.isBlank() || linkMatchScore(it, query) > 0 }.map { SearchResult.Link(it) }
        } else emptyList()
        val shortcutResults = if (flag == Constants.FLAG_LAUNCH_APP) {
            shortcuts.filter { query.isBlank() || SearchMatcher.matchScore(query, it.label) > 0 }.map { SearchResult.Shortcut(it) }
        } else emptyList()

        if (query.isNotBlank()) {
            if (hasContactsPermission()) {
                val contactQuery = stripContactVerb(query) ?: query
                allContacts.forEach { contact ->
                    if (contactMatchScore(contact, contactQuery) > 0) {
                        contactResults.add(contact)
                    }
                }
            }

            val filteredSettings = SettingsHelper.searchSettings(context, query)
            settingsResults.addAll(filteredSettings.take(3).map { settingsItem ->
                SearchResult.Settings(settingsItem.label, settingsItem.intent)
            })

            Calculator.evaluate(query)?.let { smartResults.add(it) }
            CurrencyHelper.parseAndConvert(query, context)?.let { smartResults.add(it) }
            TimeZoneHelper.parseAndConvert(query)?.let { smartResults.add(it) }
            DateMathHelper.evaluate(query)?.let { smartResults.add(it) }
            DayOfWeekHelper.evaluate(query)?.let { smartResults.add(it) }
            if (flag == Constants.FLAG_LAUNCH_APP) {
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
                systemCommandResults.addAll(SystemCommandHelper.search(context, query))
                val installed = appsList.mapTo(mutableSetOf()) { it.appPackage }
                appActionResults.addAll(AppActionHelper.search(context, query, installed))
            }
        }

        val allRankable = mutableListOf<SearchResult>()
        allRankable.addAll(appActionResults)
        allRankable.addAll(systemCommandResults)
        allRankable.addAll(appResults)
        allRankable.addAll(linkResults)
        allRankable.addAll(shortcutResults)
        allRankable.addAll(contactResults)
        allRankable.addAll(settingsResults)

        val ranked = rankResults(allRankable, query) { sr ->
            when (sr) {
                is SearchResult.App -> appMatchScore(sr.appLabel, query)
                is SearchResult.Link -> linkMatchScore(sr.link, query)
                is SearchResult.Shortcut -> SearchMatcher.matchScore(query, sr.shortcut.label)
                is SearchResult.Contact -> contactMatchScore(sr, query)
                is SearchResult.Settings -> SearchMatcher.matchScore(query, sr.settingsLabel)
                is SearchResult.SystemCommand -> SearchMatcher.matchScore(query, sr.title)
                is SearchResult.AppAction -> SearchMatcher.matchScore(query, sr.title)
                else -> 0
            }
        }

        val clipboardEntryHit = flag == Constants.FLAG_LAUNCH_APP &&
            query.isNotBlank() &&
            matchesClipboardTrigger(query)

        val chatGptHit = flag == Constants.FLAG_LAUNCH_APP &&
            prefs.chatGptEnabled &&
            query.isNotBlank() &&
            matchesChatGptTrigger(query, prefs.chatGptBotName)

        val chatGptHistoryHit = flag == Constants.FLAG_LAUNCH_APP &&
            prefs.chatGptEnabled &&
            query.isNotBlank() &&
            matchesChatGptHistoryTrigger(query)


        val subscriptionsHit = flag == Constants.FLAG_LAUNCH_APP &&
            query.isNotBlank() &&
            subscriptionItems.isNotEmpty() &&
            matchesSubscriptionsTrigger(query)

        // Phone-number detection: when the query is a dialable number (with or
        // without a country code), surface Call + WhatsApp actions at the very
        // top. Gated to the launcher drawer and skipped when a deterministic
        // smart answer (calc/currency/etc.) already matched so "100-50" style
        // expressions never masquerade as numbers.
        val detectedPhone = if (flag == Constants.FLAG_LAUNCH_APP && query.isNotBlank() && smartResults.isEmpty()) {
            PhoneNumberHelper.detect(query, context)
        } else null

        val offerSaveLink = flag == Constants.FLAG_LAUNCH_APP &&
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
        // Typed requests like "navigate to office" or "text ana running late" (N61, N44).
        if (flag == Constants.FLAG_LAUNCH_APP && AiGate.isOn(context) && query.isNotBlank() && smartResults.isEmpty()) {
            results += DrawerActions.rows(context, query, if (hasContactsPermission()) allContacts else emptyList())
        }
        // "split 2400 rahul ana" (N86).
        if (flag == Constants.FLAG_LAUNCH_APP && AiGate.isOn(context) && query.isNotBlank()) {
            results += com.vkpdeveloper.ftw.actions.SplitBill.rows(context, query, if (hasContactsPermission()) allContacts else emptyList())
            // "receipt" (N87): a photo of a receipt becomes a cash spend.
            val typed = query.trim().lowercase()
            // "screenshots" (N69): picked screenshots become searchable by their words.
            if ((typed.length >= 6 && ("add screenshots".startsWith(typed) || "screenshots".startsWith(typed))) || typed.startsWith("screenshot")) {
                results += SearchResult.AppAction(
                    "Add screenshots to search",
                    "Pick screenshots, find them later by their words",
                    context.packageName,
                    com.vkpdeveloper.ftw.index.ScreenshotSearch.intent(context),
                    SearchResult.AppAction.Source.DEEPLINK,
                )
            }
            if ((typed.length >= 4 && "add a receipt".startsWith(typed)) || typed.startsWith("receipt")) {
                results += SearchResult.AppAction(
                    "Add a receipt",
                    "Pick a photo, its total becomes a spend",
                    context.packageName,
                    com.vkpdeveloper.ftw.finance.Receipts.intent(context),
                    SearchResult.AppAction.Source.DEEPLINK,
                )
            }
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

    private fun rankResults(
        items: List<SearchResult>,
        query: String,
        lexicalScoreProvider: (SearchResult) -> Int
    ): List<SearchResult> {
        if (items.isEmpty()) return emptyList()

        val ranker = neuralRanker
        val factory = featureExtractorFactory
        val maxCount = appsList.maxOfOrNull { prefs.getAppOpenCount(it.appPackage) } ?: 1
        val extractor = if (ranker != null && factory != null) factory() else null
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)

        val scored = items.map { sr ->
            val lexicalScore = if (query.isBlank()) 0 else lexicalScoreProvider(sr)
            val frecency = when (sr) {
                is SearchResult.App -> prefs.getAppOpenCount(sr.appPackage).toFloat() / maxCount.coerceAtLeast(1)
                is SearchResult.Link -> prefs.getAppOpenCount(LinkController.essentialKey(sr.link.id)).toFloat() / maxCount.coerceAtLeast(1)
                is SearchResult.Shortcut -> prefs.getAppOpenCount(sr.shortcut.key).toFloat() / maxCount.coerceAtLeast(1)
                else -> 0f
            }
            val di = toDrawerItem(sr)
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
                prefs.getTimeBucketAffinity(sr.appPackage, bucket)
            } else 0f

            // Work-profile apps and shortcuts sit just below personal ones and links on ties.
            val personal = (sr is SearchResult.App && sr.user == myUserHandle) ||
                (sr is SearchResult.Shortcut && sr.shortcut.user == myUserHandle) ||
                sr is SearchResult.Link
            val finalScore = lexicalScore * 100f + behavioralScore * 10f + contextBoost * 2f +
                if (personal) 0.1f else 0f
            Pair(sr, finalScore)
        }

        return scored.sortedWith(
            compareByDescending<Pair<SearchResult, Float>> { it.second }
                .thenBy { SearchMatcher.normalize(it.first.label) }
        ).map { it.first }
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
    private fun linkMatchScore(link: SavedLink, query: String): Int {
        val compactQuery = SearchMatcher.compact(query)
        val inAddress = compactQuery.length >= 4 &&
            SearchMatcher.compact(link.url.substringAfter("://")).contains(compactQuery)
        return maxOf(
            SearchMatcher.matchScore(query, link.name),
            SearchMatcher.matchScore(query, LinkUrls.host(link.url)),
            if (inAddress) 72 else 0,
        )
    }

    private fun appMatchScore(appLabel: String, query: String): Int =
        SearchMatcher.matchScore(query, appLabel)

    private fun indexedAppFor(app: AppModel) = AppIndex.indexedAppFor(app)

    private fun shouldHideAppFromLauncherSearch(app: AppModel): Boolean {
        if (flag != Constants.FLAG_LAUNCH_APP) return false
        val normalizedLabel = SearchMatcher.normalize(app.appLabel)
        if (normalizedLabel != "settings" && normalizedLabel != "system settings") return false
        val normalizedPackage = app.appPackage.lowercase()
        val normalizedActivity = app.activityClassName?.lowercase().orEmpty()
        return normalizedPackage.contains("settings") || normalizedActivity.contains("settings")
    }

    private fun contactMatchScore(contact: SearchResult.Contact, query: String): Int =
        maxOf(
            SearchMatcher.matchScore(query, contact.name),
            phoneMatchScore(contact.phoneNumber, query)
        )

    private fun phoneMatchScore(phoneNumber: String, query: String): Int {
        val normalizedQuery = query.filter { it.isDigit() || it == '+' }
        if (normalizedQuery.isBlank()) return 0
        val normalizedPhoneNumber = phoneNumber.filter { it.isDigit() || it == '+' }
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

package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserHandle
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.ai.AiAppDetector
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.helper.AppActionHelper
import com.vkpdeveloper.ftw.helper.Calculator
import com.vkpdeveloper.ftw.helper.CurrencyHelper
import com.vkpdeveloper.ftw.helper.DateMathHelper
import com.vkpdeveloper.ftw.helper.DayOfWeekHelper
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

    var neuralRanker: NeuralRanker? = null
    var selectionCount: Int = 0
    var featureExtractorFactory: (() -> FeatureExtractor)? = null

    // Context signals for boosting
    var isCharging: Boolean = false
    var lastOpenedApp: String? = null

    var clipboardMode: Boolean = false
    var clipboardEntries: List<SearchResult.ClipboardItem> = emptyList()

    var aiMode: Boolean = false
    var selectedLogKind: String? = null

    var subscriptionsMode: Boolean = false
    var subscriptionItems: List<SearchResult.SubscriptionItem> = emptyList()

    private val _searchResults = MutableStateFlow<List<SearchResult>>(emptyList())
    val searchResults: StateFlow<List<SearchResult>> = _searchResults

    private val _lastQuery = MutableStateFlow("")
    val lastQuery: StateFlow<String> = _lastQuery

    fun setAppList(apps: MutableList<AppModel>) {
        this.appsList = apps
    }

    fun setContacts(contacts: List<SearchResult.Contact>) {
        this.allContacts = contacts
    }

    val currentResults: List<SearchResult> get() = _searchResults.value

    suspend fun filter(rawQuery: String) {
        _lastQuery.value = rawQuery
        val results = withContext(Dispatchers.Default) {
            PerfLog.measure("drawer.filter") { performFiltering(rawQuery) }
        }
        if (_lastQuery.value == rawQuery) {
            _searchResults.value = results
        }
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

        if (aiMode) {
            val repo = com.vkpdeveloper.ftw.logs.QuickLogRepository(context)
            val results = mutableListOf<SearchResult>()
            val kind = selectedLogKind
            results += SearchResult.AiBack(if (kind != null) "← Logs" else "← Apps")
            val items = if (kind != null) {
                repo.weekFiles(kind).map { (label, path) -> SearchResult.AiFileItem(label, path) }
            } else {
                listOf(
                    SearchResult.AiFileItem("Habits", listOf("habit.json")),
                    SearchResult.AiFileItem("Budget", listOf("finance", "budget.json")),
                    SearchResult.AiFileItem("Deep Work", listOf("deep-work.json")),
                ) + repo.logKinds().map { k ->
                    SearchResult.AiFileItem(k.replaceFirstChar { it.uppercase() }, listOf("log-kind", k))
                }
            }
            val q = query.lowercase()
            results += if (q.isBlank()) items else items.filter { it.fileLabel.lowercase().contains(q) }
            return results
        }

        val appResults = mutableListOf<SearchResult.App>()
        val contactResults = mutableListOf<SearchResult.Contact>()
        val smartResults = mutableListOf<SearchResult>()
        val settingsResults = mutableListOf<SearchResult>()
        val systemCommandResults = mutableListOf<SearchResult.SystemCommand>()
        val appActionResults = mutableListOf<SearchResult.AppAction>()
        val workflowResults = mutableListOf<SearchResult.WorkflowRun>()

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
                WorkflowRegistry.snapshot()
                    .asSequence()
                    .filter { it.enabled }
                    .mapNotNull { wf ->
                        val score = SearchMatcher.matchScore(query, wf.name)
                        if (score == 0) null else score to wf
                    }
                    .sortedByDescending { it.first }
                    .take(4)
                    .forEach { (_, wf) ->
                        workflowResults.add(
                            SearchResult.WorkflowRun(
                                workflowId = wf.id,
                                title = wf.name,
                                subtitle = "Workflow · ${wf.actions.size} step${if (wf.actions.size == 1) "" else "s"}",
                            )
                        )
                    }
            }
        }

        val allRankable = mutableListOf<SearchResult>()
        allRankable.addAll(workflowResults)
        allRankable.addAll(appActionResults)
        allRankable.addAll(systemCommandResults)
        allRankable.addAll(appResults)
        allRankable.addAll(contactResults)
        allRankable.addAll(settingsResults)

        val ranked = rankResults(allRankable, query) { sr ->
            when (sr) {
                is SearchResult.App -> appMatchScore(sr.appLabel, query)
                is SearchResult.Contact -> contactMatchScore(sr, query)
                is SearchResult.Settings -> SearchMatcher.matchScore(query, sr.settingsLabel)
                is SearchResult.SystemCommand -> SearchMatcher.matchScore(query, sr.title)
                is SearchResult.AppAction -> SearchMatcher.matchScore(query, sr.title)
                is SearchResult.WorkflowRun -> SearchMatcher.matchScore(query, sr.title)
                else -> 0
            }
        }

        val clipboardEntryHit = flag == Constants.FLAG_LAUNCH_APP &&
            query.isNotBlank() &&
            matchesClipboardTrigger(query)

        val askAiHit = flag == Constants.FLAG_LAUNCH_APP &&
            query.isNotBlank() &&
            AiAppDetector.hasAny() &&
            matchesAiTrigger(query)

        val chatGptHit = flag == Constants.FLAG_LAUNCH_APP &&
            prefs.chatGptEnabled &&
            query.isNotBlank() &&
            matchesChatGptTrigger(query)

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

        val results = mutableListOf<SearchResult>()
        if (detectedPhone != null) {
            results += SearchResult.PhoneCall(detectedPhone.e164, detectedPhone.display)
            results += SearchResult.WhatsApp(detectedPhone.e164, detectedPhone.display)
        }
        if (askAiHit) {
            results += SearchResult.AskAi(appCount = AiAppDetector.installedAiApps.size)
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

        if (query.isNotBlank()) {
            val trimmed = query.trim()
            // No installed app matched the query. If it reads like an app name
            // (and isn't a deterministic smart answer), offer to look it up in
            // the Play Store — even when contacts/settings/etc. did match.
            val offerPlayStore = flag == Constants.FLAG_LAUNCH_APP &&
                appResults.isEmpty() &&
                smartResults.isEmpty() &&
                looksLikeAppName(trimmed)
            if (offerPlayStore) {
                results.add(SearchResult.PlayStoreSearch(trimmed))
            }
            if (results.isEmpty() || (results.size == 1 && offerPlayStore)) {
                // Nothing actionable beyond the Play Store hint — add the
                // generic web-search fallback too.
                results.add(SearchResult.WebSearch(trimmed))
            }
        }

        return results
    }

    /**
     * Heuristic for "this query could be an app the user wants to install":
     * short-ish, contains letters, and isn't a leftover math/symbol expression.
     */
    private fun looksLikeAppName(query: String): Boolean {
        if (query.length < 2 || query.length > 30) return false
        if (query.none { it.isLetter() }) return false
        // Reject expression-like queries (operators / lots of digits).
        if (query.any { it in "+-*/=%^" }) return false
        val digits = query.count { it.isDigit() }
        return digits <= query.length / 2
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

            val finalScore = lexicalScore * 100f + behavioralScore * 10f + contextBoost * 2f +
                if (sr is SearchResult.App && sr.user == myUserHandle) 0.1f else 0f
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

    private fun matchesAiTrigger(query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isBlank()) return false
        return q == "ai" || q == "ask" || q == "ask ai" || "ask ai".startsWith(q) && q.length >= 4
    }

    private fun matchesChatGptTrigger(query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.length < 2) return false
        // Prefix-match "new chat" only, so "ne", "new", "new c" surface New
        // Chat while "chat"/"chatgpt"/"gpt" stay reserved for app search.
        val phrases = listOf("new chat", "newchat")
        return phrases.any { it == q || it.startsWith(q) }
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
        is SearchResult.WorkflowRun -> DrawerItem.SmartResult(
            type = SmartType.WORKFLOW,
            query = _lastQuery.value,
            displayText = sr.title
        )
        else -> null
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

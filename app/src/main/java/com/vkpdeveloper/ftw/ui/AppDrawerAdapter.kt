package com.vkpdeveloper.ftw.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.UserHandle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Filter
import android.widget.Filterable
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.databinding.AdapterAppDrawerBinding
import com.vkpdeveloper.ftw.databinding.ItemContactBinding
import com.vkpdeveloper.ftw.databinding.ItemCurrencyBinding
import com.vkpdeveloper.ftw.databinding.ItemCalculatorBinding
import com.vkpdeveloper.ftw.databinding.ItemTimezoneBinding
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.Calculator
import com.vkpdeveloper.ftw.helper.CurrencyHelper
import com.vkpdeveloper.ftw.helper.TimeZoneHelper
import com.vkpdeveloper.ftw.helper.SearchMatcher
import com.vkpdeveloper.ftw.helper.SettingsHelper
import com.vkpdeveloper.ftw.helper.AppActionHelper
import com.vkpdeveloper.ftw.helper.DateMathHelper
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.helper.hideKeyboard
import com.vkpdeveloper.ftw.helper.isSystemApp
import com.vkpdeveloper.ftw.helper.showKeyboard
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ranker.DrawerItem
import com.vkpdeveloper.ftw.ranker.FeatureExtractor
import com.vkpdeveloper.ftw.ranker.NeuralRanker
import com.vkpdeveloper.ftw.ranker.SmartType
import android.os.Process
import kotlin.math.exp

class AppDrawerAdapter(
    private var flag: Int,
    private val appLabelGravity: Int,
    private val appClickListener: (AppModel) -> Unit,
    private val contactClickListener: (SearchResult.Contact) -> Unit,
    private val calculatorClickListener: (SearchResult.Calculator) -> Unit,
    private val currencyClickListener: (SearchResult.Currency) -> Unit,
    private val timezoneClickListener: (SearchResult.TimeZone) -> Unit,
    private val settingsClickListener: (SearchResult.Settings) -> Unit,
    private val dateMathClickListener: (SearchResult.DateMath) -> Unit,
    private val systemCommandClickListener: (SearchResult.SystemCommand) -> Unit,
    private val appActionClickListener: (SearchResult.AppAction) -> Unit,
    private val workflowRunClickListener: (SearchResult.WorkflowRun) -> Unit,
    private val clipboardHistoryClickListener: (SearchResult.ClipboardHistory) -> Unit,
    private val clipboardBackClickListener: () -> Unit,
    private val clipboardItemClickListener: (SearchResult.ClipboardItem) -> Unit,
    private val clipboardItemDeleteListener: (SearchResult.ClipboardItem) -> Unit,
    private val appInfoListener: (AppModel) -> Unit,
    private val appDeleteListener: (AppModel) -> Unit,
    private val appHideListener: (AppModel, Int) -> Unit,
    private val appRenameListener: (AppModel, String) -> Unit,
    private val context: Context,
    var neuralRanker: NeuralRanker? = null,
    var featureExtractorFactory: (() -> FeatureExtractor)? = null,
    var selectionCount: Int = 0,
    var onResultsPublished: (() -> Unit)? = null,
) : ListAdapter<SearchResult, RecyclerView.ViewHolder>(DIFF_CALLBACK), Filterable {

    companion object {
        const val VIEW_TYPE_APP = 0
        const val VIEW_TYPE_CONTACT = 1
        const val VIEW_TYPE_CALCULATOR = 2
        const val VIEW_TYPE_CURRENCY = 3
        const val VIEW_TYPE_SETTINGS = 4
        const val VIEW_TYPE_TIMEZONE = 5
        const val VIEW_TYPE_DATE_MATH = 6
        const val VIEW_TYPE_SYSTEM_COMMAND = 7
        const val VIEW_TYPE_APP_ACTION = 8
        const val VIEW_TYPE_WORKFLOW_RUN = 9
        const val VIEW_TYPE_CLIPBOARD_ENTRY = 10
        const val VIEW_TYPE_CLIPBOARD_BACK = 11
        const val VIEW_TYPE_CLIPBOARD_ITEM = 12

        val DIFF_CALLBACK = object : DiffUtil.ItemCallback<SearchResult>() {
            override fun areItemsTheSame(oldItem: SearchResult, newItem: SearchResult): Boolean {
                return when {
                    oldItem is SearchResult.App && newItem is SearchResult.App ->
                        oldItem.appPackage == newItem.appPackage && oldItem.user == newItem.user
                    oldItem is SearchResult.Contact && newItem is SearchResult.Contact ->
                        oldItem.phoneNumber == newItem.phoneNumber
                    oldItem is SearchResult.Calculator && newItem is SearchResult.Calculator ->
                        oldItem.expression == newItem.expression
                    oldItem is SearchResult.Currency && newItem is SearchResult.Currency ->
                        oldItem.fromCurrency == newItem.fromCurrency && oldItem.toCurrency == newItem.toCurrency && oldItem.fromAmount == newItem.fromAmount
                    oldItem is SearchResult.Settings && newItem is SearchResult.Settings ->
                        oldItem.settingsLabel == newItem.settingsLabel
                    oldItem is SearchResult.TimeZone && newItem is SearchResult.TimeZone ->
                        oldItem.inputTime == newItem.inputTime && oldItem.fromTz == newItem.fromTz && oldItem.toTz == newItem.toTz
                    oldItem is SearchResult.DateMath && newItem is SearchResult.DateMath ->
                        oldItem.expression == newItem.expression
                    oldItem is SearchResult.SystemCommand && newItem is SearchResult.SystemCommand ->
                        oldItem.id == newItem.id
                    oldItem is SearchResult.AppAction && newItem is SearchResult.AppAction ->
                        oldItem.title == newItem.title && oldItem.packageName == newItem.packageName
                    oldItem is SearchResult.WorkflowRun && newItem is SearchResult.WorkflowRun ->
                        oldItem.workflowId == newItem.workflowId
                    oldItem is SearchResult.ClipboardHistory && newItem is SearchResult.ClipboardHistory -> true
                    oldItem is SearchResult.ClipboardBack && newItem is SearchResult.ClipboardBack -> true
                    oldItem is SearchResult.ClipboardItem && newItem is SearchResult.ClipboardItem ->
                        oldItem.id == newItem.id
                    else -> false
                }
            }

            override fun areContentsTheSame(oldItem: SearchResult, newItem: SearchResult): Boolean =
                oldItem == newItem
        }
    }

    private val prefs = Prefs(context)
    private val appFilter = createAppFilter()
    private val myUserHandle = Process.myUserHandle()

    var appsList: MutableList<AppModel> = mutableListOf()
    private var allContacts: List<SearchResult.Contact> = mutableListOf()
    var searchResults: MutableList<SearchResult> = mutableListOf()

    var clipboardMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                filter.filter(lastQuery)
            }
        }
    var clipboardEntries: List<SearchResult.ClipboardItem> = emptyList()
        set(value) {
            field = value
            if (clipboardMode) filter.filter(lastQuery)
        }

    private var lastQuery: String = ""

    override fun getItemViewType(position: Int): Int {
        return when (searchResults.getOrNull(position)) {
            is SearchResult.App -> VIEW_TYPE_APP
            is SearchResult.Contact -> VIEW_TYPE_CONTACT
            is SearchResult.Calculator -> VIEW_TYPE_CALCULATOR
            is SearchResult.Currency -> VIEW_TYPE_CURRENCY
            is SearchResult.Settings -> VIEW_TYPE_SETTINGS
            is SearchResult.TimeZone -> VIEW_TYPE_TIMEZONE
            is SearchResult.DateMath -> VIEW_TYPE_DATE_MATH
            is SearchResult.SystemCommand -> VIEW_TYPE_SYSTEM_COMMAND
            is SearchResult.AppAction -> VIEW_TYPE_APP_ACTION
            is SearchResult.WorkflowRun -> VIEW_TYPE_WORKFLOW_RUN
            is SearchResult.ClipboardHistory -> VIEW_TYPE_CLIPBOARD_ENTRY
            is SearchResult.ClipboardBack -> VIEW_TYPE_CLIPBOARD_BACK
            is SearchResult.ClipboardItem -> VIEW_TYPE_CLIPBOARD_ITEM
            else -> VIEW_TYPE_APP
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            VIEW_TYPE_APP -> AppViewHolder(
                AdapterAppDrawerBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
            VIEW_TYPE_CONTACT -> ContactViewHolder(
                ItemContactBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
            VIEW_TYPE_CALCULATOR -> CalculatorViewHolder(
                ItemCalculatorBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
            VIEW_TYPE_CURRENCY -> CurrencyViewHolder(
                ItemCurrencyBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
            VIEW_TYPE_TIMEZONE -> TimeZoneViewHolder(
                ItemTimezoneBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
            VIEW_TYPE_DATE_MATH -> TimeZoneViewHolder(
                ItemTimezoneBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
            VIEW_TYPE_SYSTEM_COMMAND, VIEW_TYPE_APP_ACTION, VIEW_TYPE_WORKFLOW_RUN -> TimeZoneViewHolder(
                ItemTimezoneBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
            VIEW_TYPE_CLIPBOARD_ENTRY, VIEW_TYPE_CLIPBOARD_BACK, VIEW_TYPE_CLIPBOARD_ITEM -> TimeZoneViewHolder(
                ItemTimezoneBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
            VIEW_TYPE_SETTINGS -> AppViewHolder(
                AdapterAppDrawerBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
            else -> AppViewHolder(
                AdapterAppDrawerBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        try {
            if (searchResults.size == 0 || position == RecyclerView.NO_POSITION) return
            val item = searchResults[holder.bindingAdapterPosition]
            when (holder) {
                is AppViewHolder -> {
                    when (item) {
                        is SearchResult.App -> holder.bind(
                            flag,
                            appLabelGravity,
                            myUserHandle,
                            item,
                            appClickListener,
                            appDeleteListener,
                            appInfoListener,
                            appHideListener,
                            appRenameListener
                        )
                        is SearchResult.Settings -> holder.bindSettings(item, settingsClickListener)
                        else -> {}
                    }
                }
                is ContactViewHolder -> (item as? SearchResult.Contact)?.let {
                    holder.bind(it, contactClickListener)
                }
                is CalculatorViewHolder -> (item as? SearchResult.Calculator)?.let {
                    holder.bind(it, calculatorClickListener)
                }
                is CurrencyViewHolder -> (item as? SearchResult.Currency)?.let {
                    holder.bind(it, currencyClickListener)
                }
                is TimeZoneViewHolder -> when (item) {
                    is SearchResult.TimeZone -> holder.bind(item, timezoneClickListener)
                    is SearchResult.DateMath -> holder.bindDateMath(item, dateMathClickListener)
                    is SearchResult.SystemCommand -> holder.bindSystemCommand(item, systemCommandClickListener)
                    is SearchResult.AppAction -> holder.bindAppAction(item, appActionClickListener)
                    is SearchResult.WorkflowRun -> holder.bindWorkflowRun(item, workflowRunClickListener)
                    is SearchResult.ClipboardHistory -> holder.bindClipboardHistory(item, clipboardHistoryClickListener)
                    is SearchResult.ClipboardBack -> holder.bindClipboardBack(clipboardBackClickListener)
                    is SearchResult.ClipboardItem -> holder.bindClipboardItem(item, clipboardItemClickListener, clipboardItemDeleteListener)
                    else -> {}
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun getFilter(): Filter = this.appFilter

    private fun createAppFilter(): Filter {
        return object : Filter() {
            override fun performFiltering(charSearch: CharSequence?): FilterResults {
                val rawQuery = charSearch?.toString() ?: ""
                val query = rawQuery.trimStart()
                lastQuery = rawQuery

                if (clipboardMode) {
                    val q = query.lowercase()
                    val filtered = if (q.isBlank()) clipboardEntries
                    else clipboardEntries.filter { it.text.lowercase().contains(q) }
                    val results = mutableListOf<SearchResult>()
                    results += SearchResult.ClipboardBack
                    results += filtered
                    val filterResults = FilterResults()
                    filterResults.values = results
                    return filterResults
                }

                val appResults = mutableListOf<SearchResult.App>()
                val contactResults = mutableListOf<SearchResult.Contact>()
                val smartResults = mutableListOf<SearchResult>()
                val settingsResults = mutableListOf<SearchResult>()
                val systemCommandResults = mutableListOf<SearchResult.SystemCommand>()
                val appActionResults = mutableListOf<SearchResult.AppAction>()
                val workflowResults = mutableListOf<SearchResult.WorkflowRun>()

                appsList.forEach { app ->
                    if (shouldHideAppFromLauncherSearch(app)) {
                        return@forEach
                    }
                    if (query.isBlank() || appMatchScore(app.appLabel, query) > 0) {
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
                        allContacts.forEach { contact ->
                            if (contactMatchScore(contact, query) > 0) {
                                contactResults.add(contact)
                            }
                        }
                    }

                    val filteredSettings = SettingsHelper.searchSettings(context, query)
                    settingsResults.addAll(filteredSettings.map { settingsItem ->
                        SearchResult.Settings(settingsItem.label, settingsItem.intent)
                    })

                    Calculator.evaluate(query)?.let { smartResults.add(it) }
                    CurrencyHelper.parseAndConvert(query, context)?.let { smartResults.add(it) }
                    TimeZoneHelper.parseAndConvert(query)?.let { smartResults.add(it) }
                    DateMathHelper.evaluate(query)?.let { smartResults.add(it) }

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

                val sortedApps = rankResults(appResults.map { it as SearchResult }, query) {
                    appMatchScore((it as SearchResult.App).appLabel, query)
                }
                val sortedContacts = rankResults(contactResults.map { it as SearchResult }, query) {
                    contactMatchScore(it as SearchResult.Contact, query)
                }

                val clipboardEntryHit = flag == Constants.FLAG_LAUNCH_APP &&
                    query.isNotBlank() &&
                    matchesClipboardTrigger(query)

                val results = mutableListOf<SearchResult>()
                if (clipboardEntryHit) {
                    results += SearchResult.ClipboardHistory(count = clipboardEntries.size)
                }
                if (smartResults.isNotEmpty()) {
                    // Deterministic answers (calculator, currency, timezone,
                    // date math) take over the list — same as before.
                    results.addAll(smartResults)
                } else {
                    // App actions surface near the top: a leading verb like
                    // "wa <name>" should beat any incidental fuzzy match.
                    results.addAll(workflowResults)
                    results.addAll(appActionResults)
                    results.addAll(systemCommandResults)
                    results.addAll(sortedApps)
                    results.addAll(sortedContacts)
                    results.addAll(settingsResults)
                }

                val filterResults = FilterResults()
                filterResults.values = results
                return filterResults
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

                val scored = items.map { sr ->
                    val lexicalScore = if (query.isBlank()) 0 else lexicalScoreProvider(sr)
                    val frecency = if (sr is SearchResult.App) {
                        prefs.getAppOpenCount(sr.appPackage).toFloat() / maxCount.coerceAtLeast(1)
                    } else {
                        0f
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
                    val finalScore = lexicalScore * 100f + behavioralScore * 10f +
                        if (sr is SearchResult.App && sr.user == myUserHandle) 0.1f else 0f
                    Pair(sr, finalScore)
                }

                return scored.sortedWith(
                    compareByDescending<Pair<SearchResult, Float>> { it.second }
                        .thenBy { SearchMatcher.normalize(it.first.label) }
                ).map { it.first }
            }

            @Suppress("UNCHECKED_CAST")
            override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
                if ((constraint?.toString() ?: "") != lastQuery) return

                results?.values?.let {
                    val items = (it as? List<SearchResult>)?.toMutableList() ?: mutableListOf()
                    searchResults = items
                    submitList(searchResults) { onResultsPublished?.invoke() }
                }
            }
        }
    }

    private fun matchesClipboardTrigger(query: String): Boolean {
        val q = query.trim().lowercase().removePrefix("/")
        if (q.isBlank()) return false
        val triggers = listOf("clipboard", "clip", "history", "clipboard history")
        return triggers.any { it.startsWith(q) || q.startsWith(it) }
    }

    private fun hasContactsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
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
        else -> null
    }

    private fun appMatchScore(appLabel: String, query: String): Int =
        SearchMatcher.matchScore(query, appLabel)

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

    private fun sigmoid(value: Float): Float =
        (1f / (1f + exp(-value.toDouble()))).toFloat()

    fun setAppList(appsList: MutableList<AppModel>) {
        this.appsList = appsList
    }

    fun setContacts(contacts: List<SearchResult.Contact>) {
        this.allContacts = contacts
    }

    fun launchFirstInList() {
        if (searchResults.isNotEmpty()) {
            val item = searchResults[0]
            when (item) {
                is SearchResult.App -> {
                    val appModel = AppModel(
                        appLabel = item.appLabel,
                        key = null,
                        appPackage = item.appPackage,
                        activityClassName = item.activityClassName,
                        isNew = false,
                        user = item.user
                    )
                    appClickListener(appModel)
                }
                is SearchResult.Contact -> contactClickListener(item)
                is SearchResult.Calculator -> calculatorClickListener(item)
                is SearchResult.Settings -> settingsClickListener(item)
                else -> {}
            }
        }
    }

    fun launchSingleAppIfAvailable(): Boolean {
        if (searchResults.size != 1) return false
        val singleApp = searchResults[0] as? SearchResult.App ?: return false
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

    inner class AppViewHolder(private val binding: AdapterAppDrawerBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(
            flag: Int,
            appLabelGravity: Int,
            myUserHandle: UserHandle,
            app: SearchResult.App,
            clickListener: (AppModel) -> Unit,
            appDeleteListener: (AppModel) -> Unit,
            appInfoListener: (AppModel) -> Unit,
            appHideListener: (AppModel, Int) -> Unit,
            appRenameListener: (AppModel, String) -> Unit,
        ) = with(binding) {
            appHideLayout.visibility = View.GONE
            renameLayout.visibility = View.GONE
            appTitle.visibility = View.VISIBLE
            appTitle.text = app.appLabel
            appTitle.gravity = appLabelGravity
            otherProfileIndicator.isVisible = app.user != myUserHandle

            val appModel = AppModel(
                appLabel = app.appLabel,
                key = null,
                appPackage = app.appPackage,
                activityClassName = app.activityClassName,
                isNew = false,
                user = app.user
            )

            appTitle.setOnClickListener { clickListener(appModel) }
            appTitle.setOnLongClickListener {
                if (app.appPackage.isNotEmpty()) {
                    appDelete.alpha = if (root.context.isSystemApp(app.appPackage)) 0.5f else 1.0f
                    appHide.text = if (flag == Constants.FLAG_HIDDEN_APPS)
                        root.context.getString(R.string.adapter_show)
                    else
                        root.context.getString(R.string.adapter_hide)
                    appTitle.visibility = View.INVISIBLE
                    appHideLayout.visibility = View.VISIBLE
                    appRename.isVisible = flag != Constants.FLAG_HIDDEN_APPS
                }
                true
            }
            appRename.setOnClickListener {
                if (app.appPackage.isNotEmpty()) {
                    etAppRename.hint = getAppName(etAppRename.context, app.appPackage)
                    etAppRename.setText(app.appLabel)
                    etAppRename.setSelectAllOnFocus(true)
                    renameLayout.visibility = View.VISIBLE
                    appHideLayout.visibility = View.GONE
                    etAppRename.showKeyboard()
                    etAppRename.imeOptions = EditorInfo.IME_ACTION_DONE;
                }
            }
            etAppRename.onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
                if (hasFocus)
                    appTitle.visibility = View.INVISIBLE
                else
                    appTitle.visibility = View.VISIBLE
            }
            etAppRename.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    etAppRename.hint = getAppName(etAppRename.context, app.appPackage)
                }
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    etAppRename.hint = ""
                }
            })
            etAppRename.setOnEditorActionListener { _, actionCode, _ ->
                if (actionCode == EditorInfo.IME_ACTION_DONE) {
                    val renameLabel = etAppRename.text.toString().trim()
                    if (renameLabel.isNotBlank() && app.appPackage.isNotBlank()) {
                        appRenameListener(appModel, renameLabel)
                        renameLayout.visibility = View.GONE
                    }
                    true
                }
                false
            }
            tvSaveRename.setOnClickListener {
                etAppRename.hideKeyboard()
                val renameLabel = etAppRename.text.toString().trim()
                if (renameLabel.isNotBlank() && app.appPackage.isNotBlank()) {
                    appRenameListener(appModel, renameLabel)
                    renameLayout.visibility = View.GONE
                } else {
                    val packageManager = etAppRename.context.packageManager
                    appRenameListener(
                        appModel,
                        packageManager.getApplicationLabel(
                            packageManager.getApplicationInfo(app.appPackage, 0)
                        ).toString()
                    )
                    renameLayout.visibility = View.GONE
                }
            }
            appInfo.setOnClickListener { appInfoListener(appModel) }
            appDelete.setOnClickListener { appDeleteListener(appModel) }
            appMenuClose.setOnClickListener {
                appHideLayout.visibility = View.GONE
                appTitle.visibility = View.VISIBLE
            }
            appRenameClose.setOnClickListener {
                renameLayout.visibility = View.GONE
                appTitle.visibility = View.VISIBLE
            }
            appHide.setOnClickListener { appHideListener(appModel, bindingAdapterPosition) }
        }

        private fun getAppName(context: Context, appPackage: String): String {
            val packageManager = context.packageManager
            return packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(appPackage, 0)
            ).toString()
        }

        fun bindSettings(settings: SearchResult.Settings, clickListener: (SearchResult.Settings) -> Unit) = with(binding) {
            appHideLayout.visibility = View.GONE
            renameLayout.visibility = View.GONE
            appTitle.visibility = View.VISIBLE
            appTitle.text = settings.settingsLabel
            appTitle.gravity = appLabelGravity
            otherProfileIndicator.isVisible = false

            appTitle.setOnClickListener { clickListener(settings) }
            appTitle.setOnLongClickListener { true }
        }
    }

    inner class ContactViewHolder(private val binding: ItemContactBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(contact: SearchResult.Contact, clickListener: (SearchResult.Contact) -> Unit) = with(binding) {
            contactName.text = contact.name
            contactName.gravity = appLabelGravity
            contactPhone.text = contact.phoneNumber
            contactPhone.gravity = appLabelGravity
            root.setOnClickListener { clickListener(contact) }
        }
    }

    inner class CalculatorViewHolder(private val binding: ItemCalculatorBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(calculator: SearchResult.Calculator, clickListener: (SearchResult.Calculator) -> Unit) = with(binding) {
            calculatorResult.text = "= ${calculator.result}"
            calculatorResult.gravity = appLabelGravity
            root.setOnClickListener { clickListener(calculator) }
        }
    }

    inner class CurrencyViewHolder(private val binding: ItemCurrencyBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(currency: SearchResult.Currency, clickListener: (SearchResult.Currency) -> Unit) = with(binding) {
            currencyResult.text = "= ${currency.result} ${currency.toCurrency.uppercase()}"
            currencyResult.gravity = appLabelGravity
            root.setOnClickListener { clickListener(currency) }
        }
    }

    inner class TimeZoneViewHolder(private val binding: ItemTimezoneBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(tz: SearchResult.TimeZone, clickListener: (SearchResult.TimeZone) -> Unit) = with(binding) {
            timezoneResult.text = "${tz.result} ${tz.toTz}"
            timezoneResult.gravity = appLabelGravity
            timezoneHint.text = "${tz.inputTime} ${tz.fromTz}"
            timezoneHint.gravity = appLabelGravity
            root.setOnClickListener { clickListener(tz) }
        }

        fun bindDateMath(item: SearchResult.DateMath, clickListener: (SearchResult.DateMath) -> Unit) = with(binding) {
            timezoneResult.text = item.result
            timezoneResult.gravity = appLabelGravity
            timezoneHint.text = if (item.hint.isNotBlank()) "${item.expression} · ${item.hint}" else item.expression
            timezoneHint.gravity = appLabelGravity
            root.setOnClickListener { clickListener(item) }
            root.setOnLongClickListener { true }
        }

        fun bindSystemCommand(item: SearchResult.SystemCommand, clickListener: (SearchResult.SystemCommand) -> Unit) = with(binding) {
            timezoneResult.text = item.title
            timezoneResult.gravity = appLabelGravity
            timezoneHint.text = item.subtitle
            timezoneHint.gravity = appLabelGravity
            root.setOnClickListener { clickListener(item) }
            root.setOnLongClickListener { true }
        }

        fun bindAppAction(item: SearchResult.AppAction, clickListener: (SearchResult.AppAction) -> Unit) = with(binding) {
            timezoneResult.text = item.title
            timezoneResult.gravity = appLabelGravity
            timezoneHint.text = item.subtitle
            timezoneHint.gravity = appLabelGravity
            root.setOnClickListener { clickListener(item) }
            root.setOnLongClickListener { true }
        }

        fun bindWorkflowRun(item: SearchResult.WorkflowRun, clickListener: (SearchResult.WorkflowRun) -> Unit) = with(binding) {
            timezoneResult.text = item.title
            timezoneResult.gravity = appLabelGravity
            timezoneHint.text = item.subtitle
            timezoneHint.gravity = appLabelGravity
            root.setOnClickListener { clickListener(item) }
            root.setOnLongClickListener { true }
        }

        fun bindClipboardHistory(item: SearchResult.ClipboardHistory, clickListener: (SearchResult.ClipboardHistory) -> Unit) = with(binding) {
            timezoneResult.text = "Clipboard history"
            timezoneResult.gravity = appLabelGravity
            timezoneHint.text = if (item.count == 0) "empty" else "${item.count} item${if (item.count == 1) "" else "s"}"
            timezoneHint.gravity = appLabelGravity
            root.setOnClickListener { clickListener(item) }
            root.setOnLongClickListener { true }
        }

        fun bindClipboardBack(clickListener: () -> Unit) = with(binding) {
            timezoneResult.text = "← Apps"
            timezoneResult.gravity = appLabelGravity
            timezoneHint.text = "Back to app drawer"
            timezoneHint.gravity = appLabelGravity
            root.setOnClickListener { clickListener() }
            root.setOnLongClickListener { true }
        }

        fun bindClipboardItem(
            item: SearchResult.ClipboardItem,
            clickListener: (SearchResult.ClipboardItem) -> Unit,
            deleteListener: (SearchResult.ClipboardItem) -> Unit,
        ) = with(binding) {
            val preview = item.text.replace('\n', ' ').trim().take(120)
            timezoneResult.text = preview
            timezoneResult.gravity = appLabelGravity
            timezoneHint.text = formatRelative(item.timestamp)
            timezoneHint.gravity = appLabelGravity
            root.setOnClickListener { clickListener(item) }
            root.setOnLongClickListener {
                deleteListener(item)
                true
            }
        }

        private fun formatRelative(timestamp: Long): String {
            val diff = System.currentTimeMillis() - timestamp
            val mins = diff / 60_000
            return when {
                mins < 1 -> "just now"
                mins < 60 -> "${mins}m ago"
                mins < 1440 -> "${mins / 60}h ago"
                else -> "${mins / 1440}d ago"
            }
        }
    }

}

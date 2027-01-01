package com.vkpdeveloper.ftw.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.analytics.Analytics
import com.vkpdeveloper.ftw.clipboard.ClipImages
import com.vkpdeveloper.ftw.clipboard.ClipboardDatabase
import com.vkpdeveloper.ftw.clipboard.ClipboardHistory
import com.vkpdeveloper.ftw.clipboard.ClipboardWatcher
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.EnterKey
import com.vkpdeveloper.ftw.chatgpt.ChatGptFragment
import com.vkpdeveloper.ftw.chatgpt.ChatGptViewModel
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.ChatGptScreen
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.data.SearchType
import com.vkpdeveloper.ftw.finance.CurrencyController
import com.vkpdeveloper.ftw.finance.MoneyLogOverlayService
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import com.vkpdeveloper.ftw.finance.PendingMoneyTransaction
import com.vkpdeveloper.ftw.helper.AppActionHelper
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.ContactsHelper
import com.vkpdeveloper.ftw.helper.SettingsHelper
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsPane
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.link.LinkClipboard
import com.vkpdeveloper.ftw.links.LinkController
import com.vkpdeveloper.ftw.links.LinkOpener
import com.vkpdeveloper.ftw.links.LinkUrls
import com.vkpdeveloper.ftw.links.SavedLink
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcut
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcuts
import com.vkpdeveloper.ftw.helper.openAppInfo
import com.vkpdeveloper.ftw.helper.openSearch
import com.vkpdeveloper.ftw.helper.isSystemApp
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.helper.uninstall
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.ranker.SearchPick
import com.vkpdeveloper.ftw.ranker.UsageIds
import com.vkpdeveloper.ftw.ranker.UsageStore
import com.vkpdeveloper.ftw.ranker.usageId
import com.vkpdeveloper.ftw.ui.compose.screens.AppDrawerBackdrop
import com.vkpdeveloper.ftw.ui.compose.screens.AppDrawerScreen
import com.vkpdeveloper.ftw.ui.compose.screens.home.AppSheetTarget
import com.vkpdeveloper.ftw.ui.compose.screens.home.SearchMarks
import com.vkpdeveloper.ftw.ui.compose.screens.home.Essentials
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.AppDrawerState
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.EnterAction
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.SearchHints
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.enterAction
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.enterLabel
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.mayAutoOpen
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppDrawerFragment : Fragment() {

    private lateinit var prefs: Prefs
    private lateinit var drawerState: AppDrawerState

    private var flag = Constants.FLAG_LAUNCH_APP
    private var canRename = false

    /** Set when the app list was asked for with the keyboard up or down (from a computer); otherwise Settings decides. */
    private var keyboard: Boolean? = null

    /** Set once something was opened from this search; a search closed without one is a give-up. */
    private var picked = false

    private val viewModel: MainViewModel by activityViewModels()
    private val chatGptViewModel: ChatGptViewModel by activityViewModels()
    private var clipboardCollectJob: Job? = null
    private var queryFilterJob: Job? = null

    /**
     * Bumped when data the results depend on changes (apps, links, contacts,
     * ranker). Conflated and collected with collectLatest, so the burst on
     * drawer open costs one or two filter runs instead of five.
     */
    private val refreshRequests = MutableStateFlow(0)
    private var contactsLoaded = false
    private var clipboardLoaded = false
    private var subscriptionsLoaded = false

    // Compose state
    private var query by mutableStateOf("")

    /** True once a message was sent to the AI from here: the chat replaces the results. */
    private var chatOpen by mutableStateOf(false)
    private var suppressAutoLaunch = false

    /** Search types turned off in Settings > Search, read once per drawer open. */
    private var off: Set<SearchType> = emptySet()

    /** What Enter does (Settings > Search > Enter key), read once per drawer open. */
    private var enterKey = EnterKey.SMART

    /** Set while the drawer is on screen: explains a missing grant before a command sends the user to Android. */
    private var enableCapability: EnableCapability? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        prefs = Prefs(requireContext())
        off = prefs.searchTypesOff
        enterKey = prefs.searchEnterKey
        arguments?.let {
            flag = it.getInt(Constants.Key.FLAG, Constants.FLAG_LAUNCH_APP)
            canRename = it.getBoolean(Constants.Key.RENAME, false)
            keyboard = if (it.containsKey(Constants.Key.KEYBOARD)) it.getBoolean(Constants.Key.KEYBOARD) else null
        }
        drawerState = AppDrawerState(requireContext(), flag)
        // Known already, so the first results are complete and ranked instead of moving once these load.
        viewModel.appList.value?.let { drawerState.setAppList(it.toMutableList()) }
        drawerState.usage = UsageStore.lastSnapshot(requireContext())

        loadUsage()
        initObservers()

        // Undo auto-launch: if the user came back within 500ms, restore the query
        val undoQuery = viewModel.autoLaunchUndoQuery
        if (undoQuery != null && System.currentTimeMillis() - viewModel.autoLaunchUndoTimestamp < 500) {
            query = undoQuery
            suppressAutoLaunch = true
        }
        viewModel.autoLaunchUndoQuery = null

        viewLifecycleOwner.lifecycleScope.launch {
            refreshRequests.collectLatest { drawerState.filter(query) }
        }

        // Pre-load contacts on drawer open if permission already granted
        if (flag == Constants.FLAG_LAUNCH_APP && SearchType.PEOPLE !in off &&
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        ) {
            loadContacts()
        }

        if (flag == Constants.FLAG_LAUNCH_APP) {
            ClipboardWatcher.start(requireContext())
        }

        // New installs see a different "Try: …" example each time search opens.
        val launchHint = if (flag == Constants.FLAG_LAUNCH_APP) {
            SearchHints.pick(prefs.searchHintIndex, prefs.firstOpenTime, System.currentTimeMillis(), off, enterKey)
                ?.also { prefs.searchHintIndex = prefs.searchHintIndex + 1 }
        } else null

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                FtwTheme(darkTheme = true) {
                    AppDrawerBackdrop {
                    CapabilityEnabler(prefs) { enable ->
                        enableCapability = enable
                        AppDrawerScreen(
                            state = drawerState,
                            flag = flag,
                            // Always centred, matching home. The old alignment
                            // pref is ignored so search never jumps to a side.
                            appLabelGravity = Gravity.CENTER,
                            canRename = canRename,
                            autoShowKeyboard = keyboard ?: prefs.autoShowKeyboard,
                            query = query,
                            onQueryChange = ::onQueryChange,
                            onQuerySubmit = ::onQuerySubmit,
                            onRenameClick = ::onRenameClick,
                            onAppClick = ::onAppClick,
                            essentialSlotOf = { app ->
                                Essentials.list(prefs).firstOrNull { it.pkg == app.appPackage && it.user == app.user.toString() }?.slot
                            },
                            onAppToggleEssential = ::onToggleEssential,
                            searchMarksOf = ::searchMarksOf,
                            onAppLongClickInfo = ::onAppInfo,
                            onAppLongClickDelete = ::onAppDelete,
                            onAppLongClickRename = ::onAppRename,
                            onAppLongClickSetAlias = ::onAppSetAlias,
                            onContactClick = ::onContactClick,
                            onCalculatorClick = { used(Analytics.Feature.CALCULATOR); copyToClipboard(it.result) },
                            onCurrencyClick = { used(Analytics.Feature.CURRENCY); copyToClipboard(it.result) },
                            onTimezoneClick = {
                                used(Analytics.Feature.TIMEZONE)
                                copyToClipboard("${it.inputTime} ${it.fromTz} → ${it.result} ${it.toTz}")
                            },
                            onSettingsClick = ::onSettingsClick,
                            onDateMathClick = { used(Analytics.Feature.DATE_MATH); copyToClipboard(it.result) },
                            onSystemCommandClick = ::onSystemCommandClick,
                            onAppActionClick = ::onAppActionClick,
                            onClipboardHistoryClick = { used(Analytics.Feature.CLIPBOARD); enterClipboardMode() },
                            onClipboardBackClick = { exitClipboardMode() },
                            onClipboardItemClick = ::onClipboardItemClick,
                            onClipboardItemDelete = ::onClipboardItemDelete,
                            onChatGptNewChatClick = ::openNewChatGpt,
                            onChatGptHistoryClick = ::openChatGptHistory,
                            onSubscriptionsClick = { used(Analytics.Feature.SUBSCRIPTIONS); enterSubscriptionsMode() },
                            onSubscriptionsBackClick = { exitSubscriptionsMode() },
                            onPhoneCallClick = { used(Analytics.Feature.CALL_NUMBER); launchThenCloseDrawer { makeCall(it.e164) } },
                            onWhatsAppClick = { used(Analytics.Feature.WHATSAPP); openWhatsApp(it.e164) },
                            onQuickLogClick = ::onQuickLogClick,
                            onWorkoutSuggestionClick = { onQueryChange(it.newQuery) },
                            onLinkClick = ::onLinkClick,
                            onShortcutClick = ::onShortcutClick,
                            onHomeChanged = { viewModel.refreshHome(false) },
                            onOverScrollExit = ::checkMessageAndExit,
                            onKeyboardHidden = {},
                            onAiSend = ::sendToAi,
                            onWebSearch = { q ->
                                used(Analytics.Feature.WEB_SEARCH)
                                requireContext().openSearch(q)
                            },
                            enterLabelOf = ::enterLabelOf,
                            launchHint = launchHint ?: "Search",
                            chat = if (chatOpen) {
                                { SearchChat() }
                            } else null,
                        )
                    }
                    }
                }
            }
        }
    }

    /** Every use reached from search goes through here. */
    private fun used(feature: Analytics.Feature) {
        if (flag == Constants.FLAG_LAUNCH_APP) Analytics.use(requireContext(), feature, Analytics.Source.SEARCH)
    }

    // ── Query handling ──

    private fun onQueryChange(newText: String) {
        query = newText
        maybePrimeOptionalData(newText)
        queryFilterJob?.cancel()
        queryFilterJob = viewLifecycleOwner.lifecycleScope.launch {
            drawerState.filter(newText)
            // Only opening by itself waits for a pause in typing.
            delay(75)
            if (
                !suppressAutoLaunch &&
                flag == Constants.FLAG_LAUNCH_APP &&
                mayAutoOpen(newText, off, System.currentTimeMillis(), enterKey) &&
                query == newText
            ) {
                if (drawerState.launchSingleIfAvailable(::onAppClick, ::onLinkClick, ::onShortcutClick)) {
                    performHapticTick()
                    viewModel.autoLaunchUndoQuery = newText
                    viewModel.autoLaunchUndoTimestamp = System.currentTimeMillis()
                }
            }
            suppressAutoLaunch = false
        }
    }

    private fun onQuerySubmit(q: String) {
        if (flag != Constants.FLAG_LAUNCH_APP) return
        // Enter decides what opens, so a result waiting out the 75 ms pause must not open as well.
        queryFilterJob?.cancel()
        // Enter pressed before the list caught up with the last letters typed
        // (fast typing): search for exactly what is in the field first, so
        // Enter never opens a row from an older query.
        if (drawerState.resultsQuery != q) {
            queryFilterJob = viewLifecycleOwner.lifecycleScope.launch {
                drawerState.filter(q)
                if (query == q) submit(q)
            }
            return
        }
        submit(q)
    }

    private fun submit(q: String) {
        when (val action = enterAction(q, drawerState.currentResults, off, System.currentTimeMillis(), enterKey)) {
            is EnterAction.LogSpend -> {
                enqueueManualMoneyLog(action.transaction)
                used(Analytics.Feature.SPEND_LOG)
                findNavController().popBackStack(R.id.mainFragment, false)
            }
            is EnterAction.LogQuick -> action.entry.let { entry ->
                onQuickLogClick(SearchResult.QuickLog(entry.kind, entry.value, entry.note, entry.preview, entry.exercise))
            }
            EnterAction.NewChat -> openNewChatGpt()
            EnterAction.OpenSingle -> drawerState.launchSingleIfAvailable(::onAppClick, ::onLinkClick, ::onShortcutClick, byEnter = true)
            is EnterAction.AskAi -> sendToAi(action.prompt)
            is EnterAction.OpenFirst -> openFirst(action.result)
            EnterAction.WebSearch -> {
                used(Analytics.Feature.WEB_SEARCH)
                requireContext().openSearch(q)
            }
            EnterAction.None -> Unit
        }
    }

    /** The "↵ …" label at the end of the field: what Enter does for [q] right now. */
    private fun enterLabelOf(q: String, results: List<SearchResult>): String? {
        if (flag != Constants.FLAG_LAUNCH_APP) return null
        val action = enterAction(q, results, off, System.currentTimeMillis(), enterKey)
        return enterLabel(action, results) { amount ->
            CurrencyController.format(prefs, amount, decimals = if (amount % 1.0 == 0.0) 0 else 2)
        }
    }

    /** Enter with "Open first result": the same as tapping the row nearest the field. */
    private fun openFirst(result: SearchResult) {
        when (result) {
            is SearchResult.App -> onAppClick(
                AppModel(
                    appLabel = result.appLabel,
                    key = null,
                    appPackage = result.appPackage,
                    activityClassName = result.activityClassName,
                    isNew = false,
                    user = result.user,
                )
            )
            is SearchResult.Link -> onLinkClick(result.link)
            is SearchResult.Shortcut -> onShortcutClick(result.shortcut)
            is SearchResult.Contact -> onContactClick(result)
            is SearchResult.Settings -> onSettingsClick(result)
            is SearchResult.SystemCommand -> onSystemCommandClick(result)
            is SearchResult.AppAction -> onAppActionClick(result)
            is SearchResult.AskAi -> sendToAi(result.prompt)
            else -> Unit
        }
    }

    private fun onRenameClick(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            requireContext().showToast(getString(R.string.type_a_new_app_name_first))
            return
        }
        when (flag) {
            Constants.FLAG_SET_HOME_APP_1 -> prefs.appName1 = trimmed
            Constants.FLAG_SET_HOME_APP_2 -> prefs.appName2 = trimmed
            Constants.FLAG_SET_HOME_APP_3 -> prefs.appName3 = trimmed
            Constants.FLAG_SET_HOME_APP_4 -> prefs.appName4 = trimmed
            Constants.FLAG_SET_HOME_APP_5 -> prefs.appName5 = trimmed
            Constants.FLAG_SET_HOME_APP_6 -> prefs.appName6 = trimmed
            Constants.FLAG_SET_HOME_APP_7 -> prefs.appName7 = trimmed
            Constants.FLAG_SET_HOME_APP_8 -> prefs.appName8 = trimmed
        }
        findNavController().popBackStack()
    }

    // ── Click handlers ──

    private fun onAppClick(appModel: AppModel) {
        if (appModel.appPackage.isEmpty()) return
        if (flag == Constants.FLAG_LAUNCH_APP) {
            used(Analytics.Feature.APP_OPEN)
            val pick = pickOf(SearchResult.App(appModel.appLabel, appModel.appPackage, appModel.activityClassName, null, appModel.user))
            launchThenCloseDrawer { viewModel.selectedApp(appModel, flag, pick) }
        } else {
            // Set-home-app flows don't launch anything; commit and pop inline.
            viewModel.selectedApp(appModel, flag)
            findNavController().popBackStack()
        }
    }

    /**
     * Ends this search on [result]: what was typed and the row it sat in, for
     * the open call to record. Null outside launch search.
     */
    private fun pickOf(result: SearchResult): SearchPick? {
        picked = true
        if (flag != Constants.FLAG_LAUNCH_APP) return null
        val id = result.usageId()
        return SearchPick(query, drawerState.currentResults.indexOfFirst { it.usageId() == id })
    }

    /** For results search opens itself, with no shared open path to record them. */
    private fun recordPick(result: SearchResult) {
        val pick = pickOf(result) ?: return
        val id = result.usageId() ?: return
        UsageStore.recordOpen(requireContext(), id, pick)
    }

    /**
     * Starts [launch] first, so the app can load while home is rebuilt, then
     * pops to home and drains the FragmentManager in this same call. Android's
     * pause and stop are later messages on this thread, so the pop commits
     * before them. Left pending, it could miss the stop and leave a stale
     * drawer when the user returns.
     */
    private fun launchThenCloseDrawer(launch: () -> Unit) {
        try {
            launch()
        } finally {
            val popped = findNavController().popBackStack(R.id.mainFragment, false)
            if (popped) {
                parentFragmentManager.executePendingTransactions()
            }
        }
    }

    private fun onLinkClick(link: SavedLink) {
        used(Analytics.Feature.LINK)
        val pick = pickOf(SearchResult.Link(link))
        launchThenCloseDrawer { LinkOpener.open(requireContext(), link, pick) }
    }

    private fun onShortcutClick(shortcut: PinnedShortcut) {
        used(Analytics.Feature.PINNED_SHORTCUT)
        val pick = pickOf(SearchResult.Shortcut(shortcut))
        launchThenCloseDrawer { PinnedShortcuts.open(requireContext(), shortcut, pick) }
    }

    private fun onContactClick(contact: SearchResult.Contact) {
        if (flag == Constants.FLAG_LAUNCH_APP) {
            recordPick(contact)
            used(Analytics.Feature.CONTACT_CALL)
        }
        makeCall(contact.phoneNumber)
    }

    private fun onSettingsClick(settings: SearchResult.Settings) {
        recordPick(settings)
        used(if (settings.intent.action == SettingsHelper.ACTION_OPEN_APP_LOCK) Analytics.Feature.APP_LOCK else Analytics.Feature.DEVICE_SETTING)
        if (settings.intent.action == SettingsHelper.ACTION_OPEN_APP_LOCK) {
            viewModel.openAppLock.value = true
            findNavController().popBackStack(R.id.mainFragment, false)
            return
        }
        if (settings.intent.action == SettingsHelper.ACTION_OPEN_FTW_SETTINGS) {
            val pane = settings.intent.getStringExtra(SettingsHelper.EXTRA_PANE)
            viewModel.openSettingsPane.value = SettingsPane.entries.firstOrNull { it.name == pane } ?: SettingsPane.MAIN
            findNavController().popBackStack(R.id.mainFragment, false)
            return
        }
        try {
            requireContext().startActivity(settings.intent)
            findNavController().popBackStack(R.id.mainFragment, false)
        } catch (e: Exception) {
            requireContext().showToast("Couldn't open that page. Look for it in Android settings.")
        }
    }

    private fun onSystemCommandClick(command: SearchResult.SystemCommand) {
        val missing = SystemCommandHelper.missingCapability(requireContext(), command.id)
        val enable = enableCapability
        if (missing != null && enable != null) {
            val why = if (command.id == SystemCommandHelper.ID_DEEP_MODE_ON) {
                "Deep mode needs it to turn on Do Not Disturb."
            } else if (missing == Capability.DND_ACCESS) {
                "Search needs it to turn Do Not Disturb on and off."
            } else {
                "Search needs it to lock the phone, take screenshots and open recents or the notification shade."
            }
            enable(missing, why)
            return
        }
        val launched = SystemCommandHelper.perform(requireContext(), command.id)
        if (launched) {
            recordPick(command)
            used(if (command.id == SystemCommandHelper.ID_DEEP_MODE_ON) Analytics.Feature.DEEP_MODE else Analytics.Feature.SYSTEM_COMMAND)
            if (command.id == SystemCommandHelper.ID_DEEP_MODE_OFF) {
                viewModel.showDeepModeEndDialog.call()
            } else if (command.id == SystemCommandHelper.ID_DEEP_MODE_ON) {
                viewModel.showDeepModeStartSheet.call()
            }
            findNavController().popBackStack(R.id.mainFragment, false)
        } else if (command.id == SystemCommandHelper.ID_DEEP_MODE_ON) {
            requireContext().showToast("Allow Do Not Disturb for CalmOS, then try again", Toast.LENGTH_LONG)
        } else {
            requireContext().showToast("Couldn't run ${command.title}. Try it in Android settings.")
        }
    }

    private fun onAppActionClick(action: SearchResult.AppAction) {
        if (AppActionHelper.launch(requireContext(), action)) {
            recordPick(action)
            used(Analytics.Feature.APP_SHORTCUT)
            findNavController().popBackStack(R.id.mainFragment, false)
        } else {
            requireContext().showToast("Unable to open ${action.subtitle}")
        }
    }

    private fun onClipboardItemClick(item: SearchResult.ClipboardItem) {
        val image = item.image
        if (image == null) {
            copyClipboardItem(item.text)
        } else if (ClipImages.file(requireContext(), image).exists()) {
            val context = requireContext().applicationContext
            LinkClipboard.markHistoryImage(image)
            ClipImages.setClip(context, image, "clip")
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                LinkClipboard.sendHistoryImage(context, image)
            }
            requireContext().showToast("Copied image")
        } else {
            // Lost with a restore, which leaves images out of the backup.
            requireContext().showToast("That image is gone")
            onClipboardItemDelete(item)
        }
        exitClipboardMode()
    }

    private fun onClipboardItemDelete(item: SearchResult.ClipboardItem) {
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            ClipboardHistory.delete(context, item.id)
        }
    }

    private fun onAppInfo(appModel: AppModel) {
        openAppInfo(requireContext(), appModel.user, appModel.appPackage)
        findNavController().popBackStack(R.id.mainFragment, false)
    }

    private fun onToggleEssential(target: AppSheetTarget) {
        val context = requireContext()
        val label = target.app.appLabel
        val slot = target.essentialSlot
        used(Analytics.Feature.ESSENTIALS)
        if (slot != null) {
            Essentials.remove(prefs, slot)
            context.showToast("$label removed from Home")
        } else if (Essentials.add(prefs, target.app)) {
            context.showToast("$label added to Home")
        } else {
            context.showToast(context.getString(R.string.home_full, Essentials.MAX))
        }
        viewModel.refreshHome(false)
    }

    /** Pin and never-suggest, only where search learns: the launch drawer. */
    private fun searchMarksOf(app: AppModel): SearchMarks? {
        if (flag != Constants.FLAG_LAUNCH_APP) return null
        val id = UsageIds.app(app.appPackage, app.user)
        return SearchMarks(
            pinned = id in prefs.searchPinned,
            neverSuggest = id in prefs.searchNeverSuggest,
            onTogglePin = {
                prefs.searchPinned = prefs.searchPinned.toggle(id)
                loadUsage()
            },
            onToggleNeverSuggest = {
                prefs.searchNeverSuggest = prefs.searchNeverSuggest.toggle(id)
                loadUsage()
            },
        )
    }

    private fun Set<String>.toggle(id: String) = if (id in this) this - id else this + id

    private fun onAppDelete(appModel: AppModel) {
        requireContext().apply {
            if (isSystemApp(appModel.appPackage))
                showToast(getString(R.string.system_app_cannot_delete))
            else
                uninstall(appModel.appPackage)
        }
    }

    private fun onAppRename(appModel: AppModel, renameLabel: String) {
        used(Analytics.Feature.APP_RENAME)
        prefs.setAppRenameLabel(appModel.appPackage, renameLabel)
        AppIndex.invalidateDerived()
        viewModel.getAppList()
    }

    private fun onAppSetAlias(appModel: AppModel, aliases: List<String>) {
        // Controller writes Prefs + Room + memory and re-indexes; refresh the
        // current query so an alias takes effect without leaving the drawer.
        used(Analytics.Feature.APP_ALIAS)
        com.vkpdeveloper.ftw.helper.AppAliasController.setAliases(
            requireContext(), prefs, appModel.appPackage, aliases,
        )
        viewModel.getAppList()
        refreshResults()
    }

    // ── Clipboard mode ──

    private fun enterClipboardMode() {
        query = ""
        drawerState.clipboardMode = true
        ensureClipboardLoaded()
        refreshResults()
    }

    private fun exitClipboardMode() {
        drawerState.clipboardMode = false
        query = ""
        refreshResults()
    }

    private fun openNewChatGpt() {
        used(Analytics.Feature.CHAT)
        ChatGptFragment.open(findNavController(), newChat = true, backToHome = true)
    }

    /**
     * Starts a new chat with [prompt] right here: the conversation takes over
     * the page and is saved to history like any other, so closing search
     * leaves it waiting on the chat page.
     */
    private fun sendToAi(prompt: String) {
        if (prompt.isBlank()) return
        used(Analytics.Feature.CHAT)
        chatGptViewModel.refreshLocalSettings()
        chatGptViewModel.startNewChat(prompt)
        chatOpen = true
    }

    @Composable
    private fun SearchChat() {
        val state = chatGptViewModel.uiState.collectAsStateWithLifecycle().value
        ChatGptScreen(
            state = state,
            onBack = ::checkMessageAndExit,
            onConnect = chatGptViewModel::connect,
            onInputChange = chatGptViewModel::updateInput,
            onSend = chatGptViewModel::sendMessage,
            onCancel = chatGptViewModel::cancelResponse,
            onApproveTool = chatGptViewModel::approvePendingTool,
            onDenyTool = chatGptViewModel::denyPendingTool,
            onNewChat = chatGptViewModel::newChat,
            onKeepBotName = chatGptViewModel::keepCurrentBotName,
            onSelectPersona = chatGptViewModel::selectMeetYourBotPersona,
            onSkipMeetYourBotStep = chatGptViewModel::skipMeetYourBotStep,
            onRetry = chatGptViewModel::retryLastMessage,
            onRecheckBlocked = chatGptViewModel::recheckBlockedCapability,
            onContinue = chatGptViewModel::continueAnswer,
            onAnswerMemory = chatGptViewModel::answerMemorySuggestion,
            onRenameChat = chatGptViewModel::renameChat,
            onStarterSelected = chatGptViewModel::sendStarter,
            onRegenerate = chatGptViewModel::regenerateLastAnswer,
            onDeleteChat = chatGptViewModel::deleteCurrentChat,
            onOpenHistory = ::openChatGptHistory,
            // Lines the composer up with the search bar it replaces.
            horizontalPadding = 20.dp,
            fromSearch = true,
            onClose = ::checkMessageAndExit,
            onAddAttachments = chatGptViewModel::addAttachments,
            onRemoveAttachment = chatGptViewModel::removeAttachment,
            onCancelConnect = chatGptViewModel::cancelConnect,
        )
    }

    private fun openChatGptHistory() {
        used(Analytics.Feature.CHAT_HISTORY)
        ChatGptFragment.open(findNavController(), openHistory = true, backToHome = true)
    }

    private fun enterSubscriptionsMode() {
        query = ""
        drawerState.subscriptionsMode = true
        ensureSubscriptionItemsLoaded()
        refreshResults()
    }

    private fun exitSubscriptionsMode() {
        drawerState.subscriptionsMode = false
        query = ""
        refreshResults()
    }

    private fun copyClipboardItem(text: String) {
        val cm = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("clip", text))
        val preview = text.replace('\n', ' ').trim().take(40)
        requireContext().showToast("Copied: $preview")
    }

    // ── Helpers ──

    /**
     * Calls straight away when Phone calls is on in Permissions, otherwise opens the
     * dialer with the number filled in. Never asks from here.
     */
    private fun makeCall(phoneNumber: String) {
        val direct = ContextCompat.checkSelfPermission(
            requireContext(), Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED
        try {
            startActivity(Intent(if (direct) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.parse("tel:$phoneNumber")))
        } catch (e: Exception) {
            requireContext().showToast("Couldn't call. Set a default phone app in Android settings.")
        }
    }

    /**
     * Opens the given E.164 number in WhatsApp. We use the `whatsapp://send`
     * deep link (handled only by WhatsApp / WhatsApp Business, never a browser)
     * and wrap it in a chooser so the user picks which one when both are
     * installed — deliberately *not* targeting a specific package. Falls back to
     * the wa.me web link if the scheme can't be resolved.
     */
    private fun openWhatsApp(e164: String) {
        val digits = e164.removePrefix("+").filter { it.isDigit() }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("whatsapp://send?phone=$digits"))
        try {
            startActivity(Intent.createChooser(intent, "Open in WhatsApp"))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits")))
            } catch (_: Exception) {
                requireContext().showToast("WhatsApp not installed")
            }
        }
    }


    private fun copyToClipboard(text: String) {
        val clipboard = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val clip = android.content.ClipData.newPlainText("Calculator Result", text)
        clipboard.setPrimaryClip(clip)
        // No toast: the tapped row shows "copied" itself, and Android 13+ adds
        // its own clipboard confirmation on top, so a toast said it a third time.
    }

    private fun enqueueManualMoneyLog(transaction: PendingMoneyTransaction) {
        MoneyLogRepository(requireContext()).addPending(transaction)
        // Without overlay permission the service can't draw, so ask the activity
        // to show its in-app prompt now rather than on the next resume.
        (activity as? MainActivity)?.showPendingMoneyLogIfNeeded()
            ?: requireContext().startService(Intent(requireContext(), MoneyLogOverlayService::class.java))
    }

    private fun onQuickLogClick(item: SearchResult.QuickLog) {
        val entry = com.vkpdeveloper.ftw.logs.QuickLogEntry(item.kind, item.value, item.note, item.preview, item.exercise)
        val repo = com.vkpdeveloper.ftw.logs.QuickLogRepository(requireContext())
        repo.append(entry)
            .onSuccess { setNumber ->
                used(Analytics.Feature.QUICK_LOG)
                val msg = if (setNumber != null) "Logged ${item.exercise} · set $setNumber" else "Logged ${item.kind}"
                requireContext().showToast(msg)
            }
            .onFailure { requireContext().showToast(it.message ?: "Could not log") }
        findNavController().popBackStack(R.id.mainFragment, false)
    }

    private fun checkMessageAndExit() {
        // Search may close itself a moment after asking (it lets the keyboard
        // go down first); by then something else may already have left it.
        val nav = findNavController()
        if (nav.currentDestination?.id != R.id.appListFragment) return
        nav.popBackStack()
    }

    private fun performHapticTick() {
        context?.hapticTick()
    }

    // ── Observers ──

    private fun initObservers() {
        viewModel.appList.observe(viewLifecycleOwner) { apps ->
            // The first call brings the list the drawer already started with.
            if (apps != null && apps != drawerState.appsList) {
                drawerState.setAppList(apps.toMutableList())
                refreshResults()
            }
        }
        // Save link reads the saved ones too, so it doesn't offer a link twice.
        if (SearchType.LINKS !in off || SearchType.SAVE_LINK !in off) {
            LinkController.ensureLoaded(requireContext())
            viewLifecycleOwner.lifecycleScope.launch {
                LinkController.links.collect { links ->
                    drawerState.links = links
                    refreshResults()
                }
            }
        }
        if (SearchType.PINNED !in off) {
            // Re-read on every open: becoming the default launcher doesn't notify FTW.
            PinnedShortcuts.ensureLoaded(requireContext(), refresh = true)
            viewLifecycleOwner.lifecycleScope.launch {
                PinnedShortcuts.shortcuts.collect { shortcuts ->
                    drawerState.shortcuts = shortcuts.orEmpty()
                    refreshResults()
                }
            }
        }
        if (flag == Constants.FLAG_LAUNCH_APP) {
            // The first search keystroke would otherwise resolve every settings intent on the spot.
            val appContext = requireContext().applicationContext
            val settingsOn = SearchType.SETTINGS !in off
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                if (settingsOn) SettingsHelper.prewarm(appContext)
                AppActionHelper.prewarm(appContext)
            }
        }
    }

    private fun refreshResults() {
        refreshRequests.update { it + 1 }
    }

    private fun maybePrimeOptionalData(query: String) {
        if (flag != Constants.FLAG_LAUNCH_APP) return
        val trimmed = query.trim()
        if (trimmed.isBlank()) return
        if (SearchType.CLIPBOARD !in off && matchesClipboardTrigger(trimmed)) ensureClipboardLoaded()
        if (SearchType.SUBSCRIPTIONS !in off && matchesSubscriptionsTrigger(trimmed)) ensureSubscriptionItemsLoaded()
        if (SearchType.PEOPLE !in off && looksLikeContactQuery(trimmed) && !LinkUrls.isUrl(trimmed)) {
            ensureContactsLoaded()
        }
    }

    // Contacts are turned on from Setup or Settings > Search, never asked
    // for while typing.
    private fun ensureContactsLoaded() {
        if (contactsLoaded) return
        if (ContextCompat.checkSelfPermission(
                requireContext(), Manifest.permission.READ_CONTACTS
            ) == PackageManager.PERMISSION_GRANTED
        ) loadContacts()
    }

    private fun loadContacts() {
        if (contactsLoaded) return
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val contacts = ContactsHelper.indexedContacts(requireContext())
                drawerState.setContacts(contacts)
                contactsLoaded = true
                // An empty search lists people only as suggestions.
                if (query.isNotBlank() || drawerState.suggests) refreshResults()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun ensureClipboardLoaded() {
        if (clipboardLoaded) return
        clipboardLoaded = true
        ClipboardWatcher.captureNow(requireContext())
        startCollectingClipboard()
    }

    private fun startCollectingClipboard() {
        clipboardCollectJob?.cancel()
        clipboardCollectJob = viewLifecycleOwner.lifecycleScope.launch {
            ClipboardDatabase.getInstance(requireContext()).clipboardDao().observeAll()
                .collectLatest { rows ->
                    drawerState.clipboardEntries = rows.map {
                        SearchResult.ClipboardItem(id = it.id, text = it.text, timestamp = it.timestamp, image = it.image)
                    }
                    // The letter that asked for these was searched before they loaded, so its row still says "empty".
                    if (!drawerState.clipboardMode) refreshResults()
                }
        }
    }

    private fun loadSubscriptionItems() {
        val appContext = requireContext().applicationContext
        drawerState.subscriptionItems = viewLifecycleOwner.lifecycleScope.async {
            com.vkpdeveloper.ftw.finance.SubscriptionStore.loadActive(appContext).map { sub ->
                SearchResult.SubscriptionItem(
                    name = sub.name,
                    amount = sub.amount,
                    nextDue = com.vkpdeveloper.ftw.ui.compose.screens.settings.nextDueDate(sub.debitDay),
                )
            }
        }
    }

    private fun ensureSubscriptionItemsLoaded() {
        if (subscriptionsLoaded) return
        subscriptionsLoaded = true
        loadSubscriptionItems()
    }

    // ── Usage ──

    /** What you open, read once per drawer: it orders the results and, when on, the suggestions. */
    private fun loadUsage() {
        val ctx = requireContext().applicationContext
        drawerState.pinned = prefs.searchPinned
        drawerState.suggests = flag == Constants.FLAG_LAUNCH_APP && prefs.searchLearns && prefs.searchSuggests
        if (drawerState.suggests) ensureContactsLoaded()
        viewLifecycleOwner.lifecycleScope.launch {
            drawerState.usage = UsageStore.snapshot(ctx)
            refreshResults()
        }
    }

    override fun onDestroyView() {
        // Typed, saw results to open, and left without one.
        if (flag == Constants.FLAG_LAUNCH_APP && !picked && !chatOpen && query.isNotBlank() &&
            !drawerState.clipboardMode && !drawerState.subscriptionsMode &&
            drawerState.currentResults.any { it.usageId() != null }
        ) UsageStore.recordGiveUp(requireContext(), query)
        enableCapability = null
        queryFilterJob?.cancel()
        clipboardCollectJob?.cancel()
        super.onDestroyView()
    }

    private fun looksLikeContactQuery(query: String): Boolean {
        val digitCount = query.count { it.isDigit() }
        return digitCount >= 3 || query.length >= 3
    }

    private fun matchesClipboardTrigger(query: String): Boolean {
        val q = query.trim().lowercase().removePrefix("/")
        if (q.isBlank()) return false
        val triggers = listOf("clipboard", "clip", "clipboard history")
        return triggers.any { it == q || it.startsWith(q) && q.length >= 4 }
    }

    private fun matchesSubscriptionsTrigger(query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isBlank()) return false
        val triggers = listOf("subscriptions", "subscription", "subs")
        return triggers.any { it == q || it.startsWith(q) && q.length >= 4 }
    }
}

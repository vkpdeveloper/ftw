package com.vkpdeveloper.ftw.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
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
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.agentic.WorkflowEngine
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.clipboard.ClipboardDatabase
import com.vkpdeveloper.ftw.clipboard.ClipboardWatcher
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.finance.MoneyLogOverlayService
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import com.vkpdeveloper.ftw.finance.SmsTransactionParser
import com.vkpdeveloper.ftw.helper.AppActionHelper
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.ContactsHelper
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.helper.openAppInfo
import com.vkpdeveloper.ftw.helper.openSearch
import com.vkpdeveloper.ftw.helper.searchOnPlayStore
import com.vkpdeveloper.ftw.helper.isSystemApp
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.helper.uninstall
import com.vkpdeveloper.ftw.ranker.DrawerItem
import com.vkpdeveloper.ftw.ranker.FeatureExtractor
import com.vkpdeveloper.ftw.ranker.NeuralRanker
import com.vkpdeveloper.ftw.ranker.RankerDatabase
import com.vkpdeveloper.ftw.ranker.SelectionEvent
import com.vkpdeveloper.ftw.ranker.SmartType
import com.vkpdeveloper.ftw.ui.compose.screens.AppDrawerScreen
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.AppDrawerState
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONArray

class AppDrawerFragment : Fragment() {

    private lateinit var prefs: Prefs
    private lateinit var drawerState: AppDrawerState

    private var flag = Constants.FLAG_LAUNCH_APP
    private var canRename = false
    private var pendingPhoneNumber: String? = null

    // ── Neural ranker ──
    private var rankerDb: RankerDatabase? = null
    private var neuralRanker: NeuralRanker? = null
    private var selectionCount: Int = 0
    private var mruList: MutableList<String> = mutableListOf()
    private var transitionScores: Map<String, Float> = emptyMap()
    private var lastOpenedItemId: String? = null

    companion object {
        private const val PREF_SELECTION_COUNT = "neural_selection_count"
        private const val PREF_LAST_ITEM = "neural_last_item_id"
        private const val PREF_MRU_LIST = "neural_mru_list"
        private const val MRU_MAX_SIZE = 100
    }

    private val viewModel: MainViewModel by activityViewModels()
    private var clipboardCollectJob: Job? = null
    private var queryFilterJob: Job? = null
    private var contactsLoaded = false
    private var contactsPermissionRequested = false
    private var clipboardLoaded = false
    private var subscriptionsLoaded = false
    private var aiAppsLoaded = false

    // Compose state
    private var query by mutableStateOf("")
    private var showTip by mutableStateOf(false)
    private var showAiPicker by mutableStateOf(false)
    private var pendingAiUri by mutableStateOf<Uri?>(null)
    private var suppressAutoLaunch = false

    private val contactsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            ContactsHelper.clearCache()
            loadContacts()
        }
    }

    private val callPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        pendingPhoneNumber?.let { phoneNumber ->
            if (isGranted) makeCallInternal(phoneNumber)
            else requireContext().showToast("Call permission denied")
            pendingPhoneNumber = null
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        prefs = Prefs(requireContext())
        arguments?.let {
            flag = it.getInt(Constants.Key.FLAG, Constants.FLAG_LAUNCH_APP)
            canRename = it.getBoolean(Constants.Key.RENAME, false)
        }
        drawerState = AppDrawerState(requireContext(), flag)

        initRankerIfNeeded()
        initObservers()

        // Undo auto-launch: if the user came back within 500ms, restore the query
        val undoQuery = viewModel.autoLaunchUndoQuery
        if (undoQuery != null && System.currentTimeMillis() - viewModel.autoLaunchUndoTimestamp < 500) {
            query = undoQuery
            suppressAutoLaunch = true
        }
        viewModel.autoLaunchUndoQuery = null

        // Pre-load contacts on drawer open if permission already granted
        if (flag == Constants.FLAG_LAUNCH_APP &&
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        ) {
            loadContacts()
        }

        if (flag == Constants.FLAG_LAUNCH_APP) {
            ClipboardWatcher.start(requireContext())
        }

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                FtwTheme {
                    AppDrawerScreen(
                        state = drawerState,
                        flag = flag,
                        appLabelGravity = prefs.appLabelAlignment,
                        canRename = canRename,
                        showTip = showTip,
                        autoShowKeyboard = prefs.autoShowKeyboard,
                        query = query,
                        onQueryChange = ::onQueryChange,
                        onQuerySubmit = ::onQuerySubmit,
                        onRenameClick = ::onRenameClick,
                        onAppClick = ::onAppClick,
                        onAppLongClickInfo = ::onAppInfo,
                        onAppLongClickDelete = ::onAppDelete,
                        onAppLongClickHide = ::onAppHide,
                        onAppLongClickRename = ::onAppRename,
                        onAppLongClickSetAlias = ::onAppSetAlias,
                        onContactClick = ::onContactClick,
                        onCalculatorClick = { copyToClipboard(it.result) },
                        onCurrencyClick = { copyToClipboard(it.result) },
                        onTimezoneClick = { copyToClipboard("${it.inputTime} ${it.fromTz} → ${it.result} ${it.toTz}") },
                        onSettingsClick = ::onSettingsClick,
                        onDateMathClick = { copyToClipboard(it.result) },
                        onSystemCommandClick = ::onSystemCommandClick,
                        onAppActionClick = ::onAppActionClick,
                        onWorkflowRunClick = ::onWorkflowRunClick,
                        onClipboardHistoryClick = { enterClipboardMode() },
                        onClipboardBackClick = { exitClipboardMode() },
                        onClipboardItemClick = ::onClipboardItemClick,
                        onClipboardItemDelete = ::onClipboardItemDelete,
                        onAskAiClick = { enterAiMode() },
                        onAiBackClick = { exitAiMode() },
                        onAiFileClick = ::onAiFileClick,
                        onSubscriptionsClick = { enterSubscriptionsMode() },
                        onSubscriptionsBackClick = { exitSubscriptionsMode() },
                        onWebSearchClick = { requireContext().openSearch(it.query) },
                        onPlayStoreSearchClick = { requireContext().searchOnPlayStore(it.query) },
                        onPhoneCallClick = { closeDrawerThenLaunch { makeCall(it.e164) } },
                        onWhatsAppClick = { openWhatsApp(it.e164) },
                        onQuickLogClick = ::onQuickLogClick,
                        onWorkoutSuggestionClick = { onQueryChange(it.newQuery) },
                        onOverScrollExit = ::checkMessageAndExit,
                        onKeyboardHidden = {},
                    )
                    if (showAiPicker && pendingAiUri != null) {
                        com.vkpdeveloper.ftw.ui.compose.screens.settings.AiPickerDialog(
                            onPick = { app ->
                                showAiPicker = false
                                launchAiApp(app, pendingAiUri!!)
                                pendingAiUri = null
                            },
                            onDismiss = { showAiPicker = false; pendingAiUri = null },
                        )
                    }
                }
            }
        }
    }

    // ── Query handling ──

    private fun onQueryChange(newText: String) {
        query = newText
        showTip = false
        maybePrimeOptionalData(newText)
        queryFilterJob?.cancel()
        queryFilterJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(75)
            drawerState.filter(newText)
            if (
                !suppressAutoLaunch &&
                flag == Constants.FLAG_LAUNCH_APP &&
                newText.isNotBlank() &&
                !newText.startsWith(" ") &&
                SmsTransactionParser.parseManualSpend(newText, System.currentTimeMillis()) == null &&
                com.vkpdeveloper.ftw.logs.QuickLogParser.parse(newText) == null &&
                com.vkpdeveloper.ftw.logs.QuickLogParser.workoutSuggestions(newText) == null &&
                query == newText
            ) {
                if (drawerState.launchSingleAppIfAvailable(::onAppClick)) {
                    performHapticTick()
                    viewModel.autoLaunchUndoQuery = newText
                    viewModel.autoLaunchUndoTimestamp = System.currentTimeMillis()
                }
            }
            suppressAutoLaunch = false
        }
    }

    private fun onQuerySubmit(q: String) {
        if (flag == Constants.FLAG_LAUNCH_APP && !q.startsWith(" ")) {
            if (enqueueManualMoneyLog(q)) {
                findNavController().popBackStack(R.id.mainFragment, false)
                return
            }
            com.vkpdeveloper.ftw.logs.QuickLogParser.parse(q)?.let { entry ->
                onQuickLogClick(SearchResult.QuickLog(entry.kind, entry.value, entry.note, entry.preview, entry.exercise))
                return
            }
            if (drawerState.launchSingleAppIfAvailable(::onAppClick)) return
            if (q.isNotBlank()) {
                requireContext().openSearch(q)
                return
            }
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
            val itemId = appItemId(appModel.appPackage, appModel.user)
            val rank = drawerState.currentResults.indexOfFirst {
                it is SearchResult.App && it.appPackage == appModel.appPackage && it.user == appModel.user
            }
            val visibleIds = drawerState.currentResults.map { it.toDrawerItemId() }
            recordSelection(itemId, "app", query, rank, visibleIds)
        }
        if (flag == Constants.FLAG_LAUNCH_APP || flag == Constants.FLAG_HIDDEN_APPS) {
            // Close the drawer FIRST, then launch the app one looper tick
            // later. Launching in the same frame as popBackStack() backgrounds
            // us before the FragmentManager commits the pop, so the drawer is
            // dropped (state-loss) and is still showing — un-closable — when
            // the user returns. Popping first and deferring the launch lets the
            // pop fully commit while we're still resumed. The one-frame gap is
            // imperceptible (same home you'd see during a normal cold start).
            closeDrawerThenLaunch { viewModel.selectedApp(appModel, flag) }
        } else {
            // Set-home-app flows don't launch anything; commit and pop inline.
            viewModel.selectedApp(appModel, flag)
            findNavController().popBackStack()
        }
    }

    /**
     * Pop back to the home screen, then run [launch] once the pop has actually
     * committed. See [onAppClick] for why the launch must be deferred. The
     * runnable is queued on the main looper (not gated on view attachment), so
     * it still runs after the drawer's view is destroyed by the pop.
     */
    private fun closeDrawerThenLaunch(launch: () -> Unit) {
        findNavController().popBackStack(R.id.mainFragment, false)
        val v = view
        if (v != null) v.post { launch() } else launch()
    }

    private fun onContactClick(contact: SearchResult.Contact) {
        if (flag == Constants.FLAG_LAUNCH_APP) {
            val itemId = "contact:${contact.phoneNumber}"
            val rank = drawerState.currentResults.indexOfFirst {
                it is SearchResult.Contact && it.phoneNumber == contact.phoneNumber
            }
            val visibleIds = drawerState.currentResults.map { it.toDrawerItemId() }
            recordSelection(itemId, "contact", query, rank, visibleIds)
        }
        makeCall(contact.phoneNumber)
    }

    private fun onSettingsClick(settings: SearchResult.Settings) {
        try {
            requireContext().startActivity(settings.intent)
            findNavController().popBackStack(R.id.mainFragment, false)
        } catch (e: Exception) {
            requireContext().showToast("Unable to open settings")
        }
    }

    private fun onSystemCommandClick(command: SearchResult.SystemCommand) {
        val launched = SystemCommandHelper.perform(requireContext(), command.id)
        if (launched) {
            if (command.id == "deep_mode_off") {
                viewModel.showDeepModeEndDialog.call()
            }
            findNavController().popBackStack(R.id.mainFragment, false)
        } else {
            requireContext().showToast("Couldn't run ${command.title}")
        }
    }

    private fun onAppActionClick(action: SearchResult.AppAction) {
        if (AppActionHelper.launch(requireContext(), action)) {
            findNavController().popBackStack(R.id.mainFragment, false)
        } else {
            requireContext().showToast("Unable to open ${action.subtitle}")
        }
    }

    private fun onWorkflowRunClick(wfRun: SearchResult.WorkflowRun) {
        val wf = WorkflowRegistry.byId(requireContext(), wfRun.workflowId)
        if (wf != null) {
            WorkflowEngine.run(requireContext(), wf)
            findNavController().popBackStack(R.id.mainFragment, false)
        } else {
            requireContext().showToast("Workflow not found")
        }
    }

    private fun onClipboardItemClick(item: SearchResult.ClipboardItem) {
        copyClipboardItem(item.text)
        exitClipboardMode()
    }

    private fun onClipboardItemDelete(item: SearchResult.ClipboardItem) {
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            ClipboardDatabase.getInstance(requireContext()).clipboardDao().deleteById(item.id)
        }
    }

    private fun onAppInfo(appModel: AppModel) {
        openAppInfo(requireContext(), appModel.user, appModel.appPackage)
        findNavController().popBackStack(R.id.mainFragment, false)
    }

    private fun onAppDelete(appModel: AppModel) {
        requireContext().apply {
            if (isSystemApp(appModel.appPackage))
                showToast(getString(R.string.system_app_cannot_delete))
            else
                uninstall(appModel.appPackage)
        }
    }

    private fun onAppHide(appModel: AppModel, position: Int) {
        drawerState.removeAt(position)
        drawerState.appsList.remove(appModel)

        val newSet = mutableSetOf<String>()
        newSet.addAll(prefs.hiddenApps)
        if (flag == Constants.FLAG_HIDDEN_APPS) {
            newSet.remove(appModel.appPackage)
            newSet.remove(appModel.appPackage + "|" + appModel.user.toString())
        } else {
            newSet.add(appModel.appPackage + "|" + appModel.user.toString())
        }
        prefs.hiddenApps = newSet
        AppIndex.invalidateDerived()
        if (newSet.isEmpty()) findNavController().popBackStack()
        if (prefs.firstHide) {
            prefs.firstHide = false
            viewModel.showDialog.postValue(Constants.Dialog.HIDDEN)
            findNavController().navigate(R.id.action_appListFragment_to_settingsFragment2)
        }
        viewModel.getAppList()
        viewModel.getHiddenApps()
    }

    private fun onAppRename(appModel: AppModel, renameLabel: String) {
        prefs.setAppRenameLabel(appModel.appPackage, renameLabel)
        AppIndex.invalidateDerived()
        viewModel.getAppList()
    }

    private fun onAppSetAlias(appModel: AppModel, aliases: List<String>) {
        // Controller writes Prefs + Room + memory and re-indexes; refresh the
        // current query so an alias takes effect without leaving the drawer.
        com.vkpdeveloper.ftw.helper.AppAliasController.setAliases(
            requireContext(), prefs, appModel.appPackage, aliases,
        )
        viewModel.getAppList()
        lifecycleScope.launch { drawerState.filter(query) }
    }

    // ── Clipboard mode ──

    private fun enterClipboardMode() {
        query = ""
        drawerState.clipboardMode = true
        ensureClipboardLoaded()
        lifecycleScope.launch { drawerState.filter("") }
    }

    private fun exitClipboardMode() {
        drawerState.clipboardMode = false
        query = ""
        lifecycleScope.launch { drawerState.filter("") }
    }

    // ── AI mode ──

    private fun enterAiMode() {
        query = ""
        drawerState.aiMode = true
        drawerState.selectedLogKind = null
        ensureAiAppsLoaded()
        lifecycleScope.launch { drawerState.filter("") }
    }

    private fun exitAiMode() {
        if (drawerState.selectedLogKind != null) {
            drawerState.selectedLogKind = null
            query = ""
            lifecycleScope.launch { drawerState.filter("") }
            return
        }
        drawerState.aiMode = false
        query = ""
        lifecycleScope.launch { drawerState.filter("") }
    }

    private fun enterSubscriptionsMode() {
        query = ""
        drawerState.subscriptionsMode = true
        ensureSubscriptionItemsLoaded()
        lifecycleScope.launch { drawerState.filter("") }
    }

    private fun exitSubscriptionsMode() {
        drawerState.subscriptionsMode = false
        query = ""
        lifecycleScope.launch { drawerState.filter("") }
    }

    private fun onAiFileClick(item: SearchResult.AiFileItem) {
        if (item.path.firstOrNull() == "log-kind") {
            drawerState.selectedLogKind = item.path.getOrNull(1)
            query = ""
            lifecycleScope.launch { drawerState.filter("") }
            return
        }
        val context = requireContext()
        val prefs = Prefs(context)
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
        if (rootUri == null) { context.showToast("Set root first"); return }
        val root = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, Uri.parse(rootUri))
        var doc = root
        for (segment in item.path) { doc = doc?.findFile(segment) }
        if (doc == null) { context.showToast("${item.path.last()} not found"); return }

        val apps = com.vkpdeveloper.ftw.ai.AiAppDetector.installedAiApps
        if (apps.size == 1) {
            launchAiApp(apps.first(), doc.uri)
        } else {
            pendingAiUri = doc.uri
            showAiPicker = true
        }
    }

    private fun launchAiApp(app: com.vkpdeveloper.ftw.ai.AiApp, uri: Uri) {
        val context = requireContext()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage(app.packageName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (app.packageName == "com.openai.chatgpt") {
                putExtra(Intent.EXTRA_STREAM, uri)
            } else {
                val text = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.use { it.readText() } ?: ""
                putExtra(Intent.EXTRA_TEXT, text)
            }
        }
        context.startActivity(intent)
    }

    private fun copyClipboardItem(text: String) {
        val cm = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("clip", text))
        val preview = text.replace('\n', ' ').trim().take(40)
        requireContext().showToast("Copied: $preview")
    }

    // ── Helpers ──

    private fun makeCall(phoneNumber: String) {
        when {
            ContextCompat.checkSelfPermission(
                requireContext(), Manifest.permission.CALL_PHONE
            ) == PackageManager.PERMISSION_GRANTED -> makeCallInternal(phoneNumber)
            else -> {
                pendingPhoneNumber = phoneNumber
                callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
            }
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

    private fun makeCallInternal(phoneNumber: String) {
        try {
            val intent = Intent(Intent.ACTION_CALL)
            intent.data = Uri.parse("tel:$phoneNumber")
            startActivity(intent)
        } catch (e: SecurityException) {
            requireContext().showToast("Call permission denied")
        } catch (e: Exception) {
            requireContext().showToast("Cannot make call")
        }
    }

    private fun copyToClipboard(text: String) {
        val clipboard = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val clip = android.content.ClipData.newPlainText("Calculator Result", text)
        clipboard.setPrimaryClip(clip)
        requireContext().showToast("Copied: $text")
    }

    private fun enqueueManualMoneyLog(query: String): Boolean {
        val transaction = SmsTransactionParser.parseManualSpend(query, System.currentTimeMillis()) ?: return false
        MoneyLogRepository(requireContext()).addPending(transaction)
        requireContext().startService(Intent(requireContext(), MoneyLogOverlayService::class.java))
        return true
    }

    private fun onQuickLogClick(item: SearchResult.QuickLog) {
        val entry = com.vkpdeveloper.ftw.logs.QuickLogEntry(item.kind, item.value, item.note, item.preview, item.exercise)
        val repo = com.vkpdeveloper.ftw.logs.QuickLogRepository(requireContext())
        repo.append(entry)
            .onSuccess { setNumber ->
                val msg = if (setNumber != null) "Logged ${item.exercise} · set $setNumber" else "Logged ${item.kind}"
                requireContext().showToast(msg)
            }
            .onFailure { requireContext().showToast(it.message ?: "Could not log") }
        findNavController().popBackStack(R.id.mainFragment, false)
    }

    private fun checkMessageAndExit() {
        findNavController().popBackStack()
        if (flag == Constants.FLAG_LAUNCH_APP)
            viewModel.checkForMessages.call()
    }

    @Suppress("DEPRECATION")
    private fun performHapticTick() {
        try {
            val ctx = context ?: return
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (ctx.getSystemService(android.content.Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                ctx.getSystemService(android.content.Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            } else {
                vibrator.vibrate(10L)
            }
        } catch (_: SecurityException) { }
    }

    // ── Observers ──

    private fun initObservers() {
        viewModel.firstOpen.observe(viewLifecycleOwner) {
            if (it && flag == Constants.FLAG_LAUNCH_APP) {
                showTip = true
            }
        }
        if (flag == Constants.FLAG_HIDDEN_APPS) {
            viewModel.hiddenApps.observe(viewLifecycleOwner) {
                it?.let {
                    drawerState.setAppList(it.toMutableList())
                    lifecycleScope.launch { drawerState.filter(query) }
                }
            }
        } else {
            viewModel.appList.observe(viewLifecycleOwner) {
                it?.let { appModels ->
                    drawerState.setAppList(appModels.toMutableList())
                    lifecycleScope.launch { drawerState.filter(query) }
                }
            }
        }
    }

    private fun maybePrimeOptionalData(query: String) {
        if (flag != Constants.FLAG_LAUNCH_APP) return
        val trimmed = query.trim()
        if (trimmed.isBlank()) return
        if (matchesClipboardTrigger(trimmed)) ensureClipboardLoaded()
        if (matchesSubscriptionsTrigger(trimmed)) ensureSubscriptionItemsLoaded()
        if (matchesAiTrigger(trimmed)) {
            ensureAiAppsLoaded()
        }
        if (looksLikeContactQuery(trimmed)) {
            ensureContactsLoaded()
        }
    }

    private fun ensureContactsLoaded() {
        if (contactsLoaded) return
        when {
            ContextCompat.checkSelfPermission(
                requireContext(), Manifest.permission.READ_CONTACTS
            ) == PackageManager.PERMISSION_GRANTED -> loadContacts()
            !contactsPermissionRequested -> {
                contactsPermissionRequested = true
                contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
            }
        }
    }

    private fun loadContacts() {
        if (contactsLoaded) return
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val contacts = ContactsHelper.getAllContacts(requireContext())
                drawerState.setContacts(contacts)
                contactsLoaded = true
                drawerState.filter(query)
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
                        SearchResult.ClipboardItem(id = it.id, text = it.text, timestamp = it.timestamp)
                    }
                }
        }
    }

    private fun loadSubscriptionItems() {
        val subs = com.vkpdeveloper.ftw.finance.SubscriptionStore.read(requireContext())
        drawerState.subscriptionItems = subs.filter { !it.deleted }.map { sub ->
            SearchResult.SubscriptionItem(
                name = sub.name,
                amount = sub.amount,
                nextDue = com.vkpdeveloper.ftw.ui.compose.screens.settings.nextDueDate(sub.debitDay),
            )
        }
    }

    private fun ensureSubscriptionItemsLoaded() {
        if (subscriptionsLoaded) return
        subscriptionsLoaded = true
        loadSubscriptionItems()
    }

    private fun ensureAiAppsLoaded() {
        if (aiAppsLoaded) return
        aiAppsLoaded = true
        com.vkpdeveloper.ftw.ai.AiAppDetector.scan(requireContext())
    }

    // ── Neural ranker ──

    private fun initRankerIfNeeded() {
        if (flag != Constants.FLAG_LAUNCH_APP) return
        val ctx = requireContext()
        rankerDb = RankerDatabase.getInstance(ctx)
        val weightsFile = ctx.filesDir.resolve("neural_ranker_weights.bin")
        neuralRanker = NeuralRanker(weightsFile)

        val sp = ctx.getSharedPreferences("neural_ranker", android.content.Context.MODE_PRIVATE)
        selectionCount = sp.getInt(PREF_SELECTION_COUNT, 0)
        lastOpenedItemId = sp.getString(PREF_LAST_ITEM, null)
        val mruJson = sp.getString(PREF_MRU_LIST, "[]") ?: "[]"
        mruList = parseMruJson(mruJson).toMutableList()

        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            lastOpenedItemId?.let { prev ->
                transitionScores = loadTransitionScores(prev)
            }
            val cutoff = System.currentTimeMillis() - 90L * 24 * 60 * 60 * 1000
            rankerDb?.selectionEventDao()?.pruneOlderThan(cutoff)
            launch(Dispatchers.Main) { pushRankerToState() }
        }
    }

    private fun pushRankerToState() {
        drawerState.neuralRanker = neuralRanker
        drawerState.selectionCount = selectionCount
        drawerState.featureExtractorFactory = {
            val maxCount = drawerState.appsList
                .maxOfOrNull { prefs.getAppOpenCount(it.appPackage) } ?: 1
            FeatureExtractor(
                context = requireContext(),
                prefs = prefs,
                mruList = mruList.toList(),
                transitionScores = transitionScores,
                maxOpenCount = maxCount
            )
        }
        lifecycleScope.launch { drawerState.filter(query) }
    }

    private fun recordSelection(
        itemId: String,
        itemType: String,
        query: String,
        rank: Int,
        visibleItemIds: List<String>
    ) {
        val sp = requireContext().getSharedPreferences("neural_ranker", android.content.Context.MODE_PRIVATE)
        val prev = lastOpenedItemId

        mruList.remove(itemId)
        mruList.add(0, itemId)
        if (mruList.size > MRU_MAX_SIZE) mruList = mruList.take(MRU_MAX_SIZE).toMutableList()

        selectionCount++
        lastOpenedItemId = itemId

        sp.edit()
            .putInt(PREF_SELECTION_COUNT, selectionCount)
            .putString(PREF_LAST_ITEM, itemId)
            .putString(PREF_MRU_LIST, buildMruJson(mruList))
            .apply()

        drawerState.selectionCount = selectionCount

        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val db = rankerDb ?: return@launch
            val ranker = neuralRanker ?: return@launch

            db.selectionEventDao().insert(
                SelectionEvent(
                    itemId = itemId,
                    itemType = itemType,
                    query = query,
                    rankAtSelection = rank,
                    visibleItems = JSONArray(visibleItemIds).toString(),
                    timestamp = System.currentTimeMillis()
                )
            )

            if (prev != null) {
                db.transitionDao().upsert(prev, itemId)
                transitionScores = loadTransitionScores(prev)
            }

            val maxCount = drawerState.appsList
                .maxOfOrNull { prefs.getAppOpenCount(it.appPackage) } ?: 1
            val extractor = FeatureExtractor(
                context = requireContext(),
                prefs = prefs,
                mruList = mruList.toList(),
                transitionScores = transitionScores,
                maxOpenCount = maxCount
            )

            val chosenItem = visibleItemIdToDrawerItem(itemId, query)
            val chosenFeatures = chosenItem?.let { extractor.extract(it, query) }

            if (chosenFeatures != null) {
                val unchosenFeatures = visibleItemIds
                    .filter { it != itemId }
                    .mapNotNull { id -> visibleItemIdToDrawerItem(id, query)?.let { extractor.extract(it, query) } }

                ranker.train(chosenFeatures, unchosenFeatures, steps = 4)
            }
        }
    }

    override fun onDestroyView() {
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

    private fun matchesAiTrigger(query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isBlank()) return false
        return q == "ai" || q == "ask" || q == "ask ai" || "ask ai".startsWith(q) && q.length >= 4
    }

    private fun matchesSubscriptionsTrigger(query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isBlank()) return false
        val triggers = listOf("subscriptions", "subscription", "subs")
        return triggers.any { it == q || it.startsWith(q) && q.length >= 4 }
    }

    private suspend fun loadTransitionScores(prev: String): Map<String, Float> {
        val db = rankerDb ?: return emptyMap()
        val transitions = db.transitionDao().getTransitionsFrom(prev)
        if (transitions.isEmpty()) return emptyMap()
        val total = transitions.sumOf { it.count }.toFloat().coerceAtLeast(1f)
        return transitions.associate { it.nextItem to it.count / total }
    }

    private fun visibleItemIdToDrawerItem(itemId: String, query: String): DrawerItem? {
        drawerState.currentResults.firstOrNull { it.toDrawerItemId() == itemId }?.let { searchResult ->
            return when (searchResult) {
                is SearchResult.App -> DrawerItem.App(
                    packageName = searchResult.appPackage,
                    appLabel = searchResult.appLabel,
                    isWorkProfile = searchResult.user != android.os.Process.myUserHandle()
                )
                is SearchResult.Contact -> DrawerItem.Contact(
                    phoneNumber = searchResult.phoneNumber,
                    name = searchResult.name
                )
                is SearchResult.Calculator -> DrawerItem.SmartResult(
                    type = SmartType.CALCULATOR, query = query, displayText = searchResult.label
                )
                is SearchResult.Currency -> DrawerItem.SmartResult(
                    type = SmartType.CURRENCY, query = query, displayText = searchResult.label
                )
                is SearchResult.TimeZone -> DrawerItem.SmartResult(
                    type = SmartType.TIMEZONE, query = query, displayText = searchResult.label
                )
                is SearchResult.Settings -> DrawerItem.SmartResult(
                    type = SmartType.SETTINGS, query = query, displayText = searchResult.settingsLabel
                )
                is SearchResult.DateMath -> DrawerItem.SmartResult(
                    type = SmartType.CALCULATOR, query = query, displayText = searchResult.label
                )
                is SearchResult.SystemCommand -> DrawerItem.SmartResult(
                    type = SmartType.SETTINGS, query = query, displayText = searchResult.title
                )
                is SearchResult.AppAction -> DrawerItem.SmartResult(
                    type = SmartType.SETTINGS, query = query, displayText = searchResult.title
                )
                is SearchResult.WorkflowRun -> DrawerItem.SmartResult(
                    type = SmartType.SETTINGS, query = query, displayText = searchResult.title
                )
                is SearchResult.ClipboardHistory,
                is SearchResult.ClipboardBack,
                is SearchResult.ClipboardItem,
                is SearchResult.AskAi,
                is SearchResult.AiBack,
                is SearchResult.AiFileItem,
                is SearchResult.SubscriptionsList,
                is SearchResult.SubscriptionsBack,
                is SearchResult.SubscriptionItem,
                is SearchResult.QuickLog,
                is SearchResult.WorkoutSuggestion,
                is SearchResult.PlayStoreSearch,
                is SearchResult.PhoneCall,
                is SearchResult.WhatsApp,
                is SearchResult.WebSearch -> null
            }
        }

        return when {
            itemId.startsWith("app:") -> {
                val appKey = itemId.removePrefix("app:")
                val packageName = appKey.substringBefore("|")
                val userString = appKey.substringAfter("|", "")
                val app = drawerState.appsList.find {
                    it.appPackage == packageName && (userString.isBlank() || it.user.toString() == userString)
                }
                app?.let {
                    DrawerItem.App(
                        packageName = it.appPackage,
                        appLabel = it.appLabel,
                        isWorkProfile = it.user != android.os.Process.myUserHandle()
                    )
                }
            }
            itemId.startsWith("contact:") -> {
                val phone = itemId.removePrefix("contact:")
                val contact = drawerState.currentResults.firstOrNull {
                    it is SearchResult.Contact && it.phoneNumber == phone
                } as? SearchResult.Contact
                DrawerItem.Contact(phoneNumber = phone, name = contact?.name ?: phone)
            }
            itemId.startsWith("smart:") -> {
                val typeName = itemId.removePrefix("smart:")
                val type = runCatching { SmartType.valueOf(typeName) }.getOrNull() ?: return null
                DrawerItem.SmartResult(type = type, query = query, displayText = typeName)
            }
            else -> null
        }
    }

    private fun appItemId(packageName: String, userHandle: UserHandle): String =
        "app:$packageName|$userHandle"

    private fun SearchResult.toDrawerItemId(): String = when (this) {
        is SearchResult.App -> appItemId(appPackage, user)
        is SearchResult.Contact -> "contact:$phoneNumber"
        is SearchResult.Calculator -> "smart:${SmartType.CALCULATOR.name}"
        is SearchResult.Currency -> "smart:${SmartType.CURRENCY.name}"
        is SearchResult.TimeZone -> "smart:${SmartType.TIMEZONE.name}"
        is SearchResult.Settings -> "smart:${SmartType.SETTINGS.name}:$settingsLabel"
        is SearchResult.DateMath -> "datemath:$expression"
        is SearchResult.SystemCommand -> "syscmd:$id"
        is SearchResult.AppAction -> "appaction:$packageName:$title"
        is SearchResult.WorkflowRun -> "workflow:$workflowId"
        is SearchResult.ClipboardHistory -> "clipboard:history"
        is SearchResult.ClipboardBack -> "clipboard:back"
        is SearchResult.ClipboardItem -> "clipboard:item:$id"
        is SearchResult.AskAi -> "ai:ask"
        is SearchResult.AiBack -> "ai:back"
        is SearchResult.AiFileItem -> "ai:file:$fileLabel"
        is SearchResult.SubscriptionsList -> "subs:list"
        is SearchResult.SubscriptionsBack -> "subs:back"
        is SearchResult.SubscriptionItem -> "subs:item:$name"
        is SearchResult.WebSearch -> "websearch:$query"
        is SearchResult.PlayStoreSearch -> "playstore:$query"
        is SearchResult.PhoneCall -> "phonecall:$e164"
        is SearchResult.WhatsApp -> "whatsapp:$e164"
        is SearchResult.QuickLog -> "quicklog:$kind"
        is SearchResult.WorkoutSuggestion -> "workoutsug:$exercise"
    }

    private fun buildMruJson(list: List<String>): String = JSONArray(list).toString()

    private fun parseMruJson(json: String): List<String> = try {
        val arr = JSONArray(json)
        (0 until arr.length()).map { arr.getString(it) }
    } catch (_: Exception) { emptyList() }

}

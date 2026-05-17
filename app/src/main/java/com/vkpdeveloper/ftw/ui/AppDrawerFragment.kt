package com.vkpdeveloper.ftw.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.UserHandle
import android.provider.ContactsContract
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.RecyclerView.Recycler
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.clipboard.ClipboardDatabase
import com.vkpdeveloper.ftw.clipboard.ClipboardWatcher
import com.vkpdeveloper.ftw.databinding.FragmentAppDrawerBinding
import com.vkpdeveloper.ftw.finance.MoneyLogOverlayService
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import com.vkpdeveloper.ftw.finance.SmsTransactionParser
import com.vkpdeveloper.ftw.helper.ContactsHelper
import com.vkpdeveloper.ftw.agentic.WorkflowEngine
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.helper.AppActionHelper
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.helper.hideKeyboard
import com.vkpdeveloper.ftw.helper.isEinkDisplay
import com.vkpdeveloper.ftw.helper.isSystemApp
import com.vkpdeveloper.ftw.helper.openAppInfo
import com.vkpdeveloper.ftw.helper.openSearch
import com.vkpdeveloper.ftw.helper.showKeyboard
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.helper.uninstall
import com.vkpdeveloper.ftw.ranker.DrawerItem
import com.vkpdeveloper.ftw.ranker.FeatureExtractor
import com.vkpdeveloper.ftw.ranker.NeuralRanker
import com.vkpdeveloper.ftw.ranker.RankerDatabase
import com.vkpdeveloper.ftw.ranker.SelectionEvent
import com.vkpdeveloper.ftw.ranker.SmartType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONArray

class AppDrawerFragment : Fragment() {

    private lateinit var prefs: Prefs
    private lateinit var adapter: AppDrawerAdapter
    private lateinit var linearLayoutManager: LinearLayoutManager

    private var flag = Constants.FLAG_LAUNCH_APP
    private var canRename = false
    private var pendingPhoneNumber: String? = null

    // ── Neural ranker ──────────────────────────────────────────────────────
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
    private var _binding: FragmentAppDrawerBinding? = null
    private val binding get() = _binding!!

    private var clipboardCollectJob: Job? = null

    private val contactsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            loadContacts()
        }
    }

    private val callPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        pendingPhoneNumber?.let { phoneNumber ->
            if (isGranted) {
                makeCallInternal(phoneNumber)
            } else {
                requireContext().showToast("Call permission denied")
            }
            pendingPhoneNumber = null
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentAppDrawerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = Prefs(requireContext())
        arguments?.let {
            flag = it.getInt(Constants.Key.FLAG, Constants.FLAG_LAUNCH_APP)
            canRename = it.getBoolean(Constants.Key.RENAME, false)
        }
        initViews()
        initSearch()
        initAdapter()
        initObservers()
        initClickListeners()
        checkContactsPermission()
        if (flag == Constants.FLAG_LAUNCH_APP) initRanker()
    }

    private fun initRanker() {
        val ctx = requireContext()
        rankerDb = RankerDatabase.getInstance(ctx)
        val weightsFile = ctx.filesDir.resolve("neural_ranker_weights.bin")
        neuralRanker = NeuralRanker(weightsFile)

        // Load persisted state from SharedPreferences
        val sp = ctx.getSharedPreferences("neural_ranker", android.content.Context.MODE_PRIVATE)
        selectionCount = sp.getInt(PREF_SELECTION_COUNT, 0)
        lastOpenedItemId = sp.getString(PREF_LAST_ITEM, null)
        val mruJson = sp.getString(PREF_MRU_LIST, "[]") ?: "[]"
        mruList = parseMruJson(mruJson).toMutableList()

        // Load transition scores for lastOpenedItemId
        CoroutineScope(Dispatchers.IO).launch {
            lastOpenedItemId?.let { prev ->
                transitionScores = loadTransitionScores(prev)
            }
            // Prune old events
            val cutoff = System.currentTimeMillis() - 90L * 24 * 60 * 60 * 1000
            rankerDb?.selectionEventDao()?.pruneOlderThan(cutoff)

            // Push state to adapter on main thread
            CoroutineScope(Dispatchers.Main).launch {
                pushRankerToAdapter()
            }
        }
    }

    private fun pushRankerToAdapter() {
        adapter.neuralRanker = neuralRanker
        adapter.selectionCount = selectionCount
        adapter.featureExtractorFactory = {
            val maxCount = adapter.appsList
                .maxOfOrNull { prefs.getAppOpenCount(it.appPackage) } ?: 1
            FeatureExtractor(
                context = requireContext(),
                prefs = prefs,
                mruList = mruList.toList(),
                transitionScores = transitionScores,
                maxOpenCount = maxCount
            )
        }
        // Re-run filter so ranking is applied immediately
        adapter.filter.filter(binding.search.query)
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

        // Update MRU
        mruList.remove(itemId)
        mruList.add(0, itemId)
        if (mruList.size > MRU_MAX_SIZE) mruList = mruList.take(MRU_MAX_SIZE).toMutableList()

        // Update selection count
        selectionCount++
        lastOpenedItemId = itemId

        sp.edit()
            .putInt(PREF_SELECTION_COUNT, selectionCount)
            .putString(PREF_LAST_ITEM, itemId)
            .putString(PREF_MRU_LIST, buildMruJson(mruList))
            .apply()

        // Update adapter state
        adapter.selectionCount = selectionCount

        CoroutineScope(Dispatchers.IO).launch {
            val db = rankerDb ?: return@launch
            val ranker = neuralRanker ?: return@launch

            // Persist event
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

            // Update transition table
            if (prev != null) {
                db.transitionDao().upsert(prev, itemId)
                transitionScores = loadTransitionScores(prev)
            }

            // Build features for training
            val maxCount = adapter.appsList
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

                val start = System.currentTimeMillis()
                ranker.train(chosenFeatures, unchosenFeatures, steps = 4)
                val elapsed = System.currentTimeMillis() - start
                android.util.Log.d("NeuralRanker", "Training step: ${elapsed}ms")
            }
        }
    }

    private suspend fun loadTransitionScores(prev: String): Map<String, Float> {
        val db = rankerDb ?: return emptyMap()
        val transitions = db.transitionDao().getTransitionsFrom(prev)
        if (transitions.isEmpty()) return emptyMap()
        val total = transitions.sumOf { it.count }.toFloat().coerceAtLeast(1f)
        return transitions.associate { it.nextItem to it.count / total }
    }

    private fun visibleItemIdToDrawerItem(itemId: String, query: String): DrawerItem? {
        adapter.searchResults.firstOrNull { it.toDrawerItemId() == itemId }?.let { searchResult ->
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
                    type = SmartType.CALCULATOR,
                    query = query,
                    displayText = searchResult.label
                )
                is SearchResult.Currency -> DrawerItem.SmartResult(
                    type = SmartType.CURRENCY,
                    query = query,
                    displayText = searchResult.label
                )
                is SearchResult.TimeZone -> DrawerItem.SmartResult(
                    type = SmartType.TIMEZONE,
                    query = query,
                    displayText = searchResult.label
                )
                is SearchResult.Settings -> DrawerItem.SmartResult(
                    type = SmartType.SETTINGS,
                    query = query,
                    displayText = searchResult.settingsLabel
                )
                // New command-palette result types — not ranked. Map to a
                // generic SmartResult so they exist in the visible-items
                // list, but the ranker will simply skip them since
                // FeatureExtractor returns no useful signal for non-app/
                // non-contact items.
                is SearchResult.DateMath -> DrawerItem.SmartResult(
                    type = SmartType.CALCULATOR,
                    query = query,
                    displayText = searchResult.label
                )
                is SearchResult.SystemCommand -> DrawerItem.SmartResult(
                    type = SmartType.SETTINGS,
                    query = query,
                    displayText = searchResult.title
                )
                is SearchResult.AppAction -> DrawerItem.SmartResult(
                    type = SmartType.SETTINGS,
                    query = query,
                    displayText = searchResult.title
                )
                is SearchResult.WorkflowRun -> DrawerItem.SmartResult(
                    type = SmartType.SETTINGS,
                    query = query,
                    displayText = searchResult.title
                )
                is SearchResult.ClipboardHistory,
                is SearchResult.ClipboardBack,
                is SearchResult.ClipboardItem -> null
            }
        }

        return when {
            itemId.startsWith("app:") -> {
                val appKey = itemId.removePrefix("app:")
                val packageName = appKey.substringBefore("|")
                val userString = appKey.substringAfter("|", "")
                val app = adapter.appsList.find {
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
                val contact = adapter.searchResults.firstOrNull {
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
        is SearchResult.App     -> appItemId(appPackage, user)
        is SearchResult.Contact -> "contact:$phoneNumber"
        is SearchResult.Calculator -> "smart:${SmartType.CALCULATOR.name}"
        is SearchResult.Currency   -> "smart:${SmartType.CURRENCY.name}"
        is SearchResult.TimeZone   -> "smart:${SmartType.TIMEZONE.name}"
        is SearchResult.Settings   -> "smart:${SmartType.SETTINGS.name}:$settingsLabel"
        is SearchResult.DateMath   -> "datemath:$expression"
        is SearchResult.SystemCommand -> "syscmd:$id"
        is SearchResult.AppAction  -> "appaction:$packageName:$title"
        is SearchResult.WorkflowRun -> "workflow:$workflowId"
        is SearchResult.ClipboardHistory -> "clipboard:history"
        is SearchResult.ClipboardBack -> "clipboard:back"
        is SearchResult.ClipboardItem -> "clipboard:item:$id"
    }

    private fun buildMruJson(list: List<String>): String =
        JSONArray(list).toString()

    private fun parseMruJson(json: String): List<String> = try {
        val arr = JSONArray(json)
        (0 until arr.length()).map { arr.getString(it) }
    } catch (_: Exception) { emptyList() }

    private fun initViews() {
        if (flag == Constants.FLAG_HIDDEN_APPS)
            binding.search.queryHint = getString(R.string.hidden_apps)
        else if (flag in Constants.FLAG_SET_HOME_APP_1..Constants.FLAG_SET_CALENDAR_APP)
            binding.search.queryHint = "Please select an app"
        try {
            val searchTextView = binding.search.findViewById<TextView>(R.id.search_src_text)
            if (searchTextView != null) {
                searchTextView.gravity = prefs.appLabelAlignment
                searchTextView.inputType = InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun checkContactsPermission() {
        when {
            ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.READ_CONTACTS
            ) == PackageManager.PERMISSION_GRANTED -> {
                loadContacts()
            }
            else -> {
                contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
            }
        }
    }

    private fun loadContacts() {
        CoroutineScope(Dispatchers.Main).launch {
            try {
                val contacts = ContactsHelper.getAllContacts(requireContext())
                adapter.setContacts(contacts)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun initSearch() {
        binding.search.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                if (flag == Constants.FLAG_LAUNCH_APP && query?.startsWith(" ") != true) {
                    if (enqueueManualMoneyLog(query.orEmpty())) {
                        binding.search.hideKeyboard()
                        findNavController().popBackStack(R.id.mainFragment, false)
                        return true
                    }
                    if (adapter.launchSingleAppIfAvailable()) {
                        binding.search.hideKeyboard()
                        return true
                    }
                    if (!query.isNullOrBlank()) {
                        binding.search.hideKeyboard()
                        requireContext().openSearch(query)
                        return true
                    }
                }
                binding.search.hideKeyboard()
                return true
            }

            override fun onQueryTextChange(newText: String): Boolean {
                try {
                    adapter.filter.filter(newText) {
                        if (
                            flag == Constants.FLAG_LAUNCH_APP &&
                            newText.isNotBlank() &&
                            newText.startsWith(" ").not() &&
                            SmsTransactionParser.parseManualSpend(newText, System.currentTimeMillis()) == null &&
                            binding.search.query?.toString() == newText
                        ) {
                            adapter.launchSingleAppIfAvailable()
                        }
                    }
                    binding.appDrawerTip.visibility = View.GONE
                    binding.appRename.visibility = if (canRename && newText.isNotBlank()) View.VISIBLE else View.GONE
                    return true
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                return false
            }
        })
    }

    private fun initAdapter() {
        adapter = AppDrawerAdapter(
            flag,
            prefs.appLabelAlignment,
            appClickListener = { appModel ->
                if (appModel.appPackage.isEmpty()) return@AppDrawerAdapter
                if (flag == Constants.FLAG_LAUNCH_APP) {
                    val itemId = appItemId(appModel.appPackage, appModel.user)
                    val rank = adapter.searchResults.indexOfFirst {
                        it is SearchResult.App && it.appPackage == appModel.appPackage && it.user == appModel.user
                    }
                    val visibleIds = adapter.searchResults.map { it.toDrawerItemId() }
                    recordSelection(itemId, "app", binding.search.query.toString(), rank, visibleIds)
                }
                viewModel.selectedApp(appModel, flag)
                if (flag == Constants.FLAG_LAUNCH_APP || flag == Constants.FLAG_HIDDEN_APPS)
                    findNavController().popBackStack(R.id.mainFragment, false)
                else
                    findNavController().popBackStack()
            },
            contactClickListener = { contact ->
                if (flag == Constants.FLAG_LAUNCH_APP) {
                    val itemId = "contact:${contact.phoneNumber}"
                    val rank = adapter.searchResults.indexOfFirst {
                        it is SearchResult.Contact && it.phoneNumber == contact.phoneNumber
                    }
                    val visibleIds = adapter.searchResults.map { it.toDrawerItemId() }
                    recordSelection(itemId, "contact", binding.search.query.toString(), rank, visibleIds)
                }
                makeCall(contact.phoneNumber)
            },
            calculatorClickListener = { calculator ->
                copyToClipboard(calculator.result)
            },
            currencyClickListener = { currency ->
                copyToClipboard(currency.result)
            },
            timezoneClickListener = { tz ->
                copyToClipboard("${tz.inputTime} ${tz.fromTz} → ${tz.result} ${tz.toTz}")
            },
            settingsClickListener = { settings ->
                try {
                    requireContext().startActivity(settings.intent)
                    findNavController().popBackStack(R.id.mainFragment, false)
                } catch (e: Exception) {
                    requireContext().showToast("Unable to open settings")
                }
            },
            dateMathClickListener = { dateMath ->
                copyToClipboard(dateMath.result)
            },
            systemCommandClickListener = { command ->
                val launched = SystemCommandHelper.perform(requireContext(), command.id)
                if (launched && SystemCommandHelper.launchesExternalUi(command.id)) {
                    binding.search.hideKeyboard()
                    findNavController().popBackStack(R.id.mainFragment, false)
                } else if (launched) {
                    // Inline action like torch toggle — pop back so the user
                    // sees the launcher, not the drawer.
                    binding.search.hideKeyboard()
                    findNavController().popBackStack(R.id.mainFragment, false)
                } else {
                    requireContext().showToast("Couldn't run ${command.title}")
                }
            },
            appActionClickListener = { action ->
                if (AppActionHelper.launch(requireContext(), action)) {
                    binding.search.hideKeyboard()
                    findNavController().popBackStack(R.id.mainFragment, false)
                } else {
                    requireContext().showToast("Unable to open ${action.subtitle}")
                }
            },
            workflowRunClickListener = { wfRun ->
                val wf = WorkflowRegistry.byId(requireContext(), wfRun.workflowId)
                if (wf != null) {
                    WorkflowEngine.run(requireContext(), wf)
                    binding.search.hideKeyboard()
                    findNavController().popBackStack(R.id.mainFragment, false)
                } else {
                    requireContext().showToast("Workflow not found")
                }
            },
            clipboardHistoryClickListener = { enterClipboardMode() },
            clipboardBackClickListener = { exitClipboardMode() },
            clipboardItemClickListener = { item ->
                copyClipboardItem(item.text)
                exitClipboardMode()
            },
            clipboardItemDeleteListener = { item ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    ClipboardDatabase.getInstance(requireContext()).clipboardDao().deleteById(item.id)
                }
            },
            appInfoListener = {
                openAppInfo(
                    requireContext(),
                    it.user,
                    it.appPackage
                )
                findNavController().popBackStack(R.id.mainFragment, false)
            },
            appDeleteListener = {
                requireContext().apply {
                    if (isSystemApp(it.appPackage))
                        showToast(getString(R.string.system_app_cannot_delete))
                    else
                        uninstall(it.appPackage)
                }
            },
            appHideListener = { appModel, position ->
                adapter.searchResults.removeAt(position)
                adapter.notifyItemRemoved(position)
                adapter.appsList.remove(appModel)

                val newSet = mutableSetOf<String>()
                newSet.addAll(prefs.hiddenApps)
                if (flag == Constants.FLAG_HIDDEN_APPS) {
                    newSet.remove(appModel.appPackage)
                    newSet.remove(appModel.appPackage + "|" + appModel.user.toString())
                } else
                    newSet.add(appModel.appPackage + "|" + appModel.user.toString())

                prefs.hiddenApps = newSet
                if (newSet.isEmpty())
                    findNavController().popBackStack()
                if (prefs.firstHide) {
                    binding.search.hideKeyboard()
                    prefs.firstHide = false
                    viewModel.showDialog.postValue(Constants.Dialog.HIDDEN)
                    findNavController().navigate(R.id.action_appListFragment_to_settingsFragment2)
                }
                viewModel.getAppList()
                viewModel.getHiddenApps()
            },
            appRenameListener = { appModel, renameLabel ->
                prefs.setAppRenameLabel(appModel.appPackage, renameLabel)
                viewModel.getAppList()
            },
            context = requireContext()
        )
        adapter.onResultsPublished = {
            binding.recyclerView.scrollToPosition(0)
        }

        linearLayoutManager = object : LinearLayoutManager(requireContext()) {
            override fun scrollVerticallyBy(
                dx: Int,
                recycler: Recycler,
                state: RecyclerView.State,
            ): Int {
                val scrollRange = super.scrollVerticallyBy(dx, recycler, state)
                val overScroll = dx - scrollRange
                if (overScroll < -10 && binding.recyclerView.scrollState == RecyclerView.SCROLL_STATE_DRAGGING)
                    checkMessageAndExit()
                return scrollRange
            }
        }

        binding.recyclerView.layoutManager = linearLayoutManager
        binding.recyclerView.adapter = adapter
        binding.recyclerView.addOnScrollListener(getRecyclerViewOnScrollListener())
        binding.recyclerView.itemAnimator = null
        if (requireContext().isEinkDisplay().not())
            binding.recyclerView.layoutAnimation =
                AnimationUtils.loadLayoutAnimation(requireContext(), R.anim.layout_anim_from_bottom)
    }

    private fun makeCall(phoneNumber: String) {
        when {
            ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.CALL_PHONE
            ) == PackageManager.PERMISSION_GRANTED -> {
                makeCallInternal(phoneNumber)
            }
            else -> {
                pendingPhoneNumber = phoneNumber
                callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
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

    private fun initObservers() {
        viewModel.firstOpen.observe(viewLifecycleOwner) {
            if (it && flag == Constants.FLAG_LAUNCH_APP) {
                binding.appDrawerTip.visibility = View.VISIBLE
                binding.appDrawerTip.isSelected = true
            }
        }
        if (flag == Constants.FLAG_HIDDEN_APPS) {
            viewModel.hiddenApps.observe(viewLifecycleOwner) {
                it?.let {
                    adapter.setAppList(it.toMutableList())
                }
            }
        } else {
            viewModel.appList.observe(viewLifecycleOwner) {
                it?.let { appModels ->
                    adapter.setAppList(appModels.toMutableList())
                    adapter.filter.filter(binding.search.query)
                }
            }
        }
    }

    private fun initClickListeners() {
        binding.appDrawerTip.setOnClickListener {
            binding.appDrawerTip.isSelected = false
            binding.appDrawerTip.isSelected = true
        }
        binding.appRename.setOnClickListener {
            val name = binding.search.query.toString().trim()
            if (name.isEmpty()) {
                requireContext().showToast(getString(R.string.type_a_new_app_name_first))
                binding.search.showKeyboard()
                return@setOnClickListener
            }

            when (flag) {
                Constants.FLAG_SET_HOME_APP_1 -> prefs.appName1 = name
                Constants.FLAG_SET_HOME_APP_2 -> prefs.appName2 = name
                Constants.FLAG_SET_HOME_APP_3 -> prefs.appName3 = name
                Constants.FLAG_SET_HOME_APP_4 -> prefs.appName4 = name
                Constants.FLAG_SET_HOME_APP_5 -> prefs.appName5 = name
                Constants.FLAG_SET_HOME_APP_6 -> prefs.appName6 = name
                Constants.FLAG_SET_HOME_APP_7 -> prefs.appName7 = name
                Constants.FLAG_SET_HOME_APP_8 -> prefs.appName8 = name
            }
            findNavController().popBackStack()
        }
    }

    private fun getRecyclerViewOnScrollListener(): RecyclerView.OnScrollListener {
        return object : RecyclerView.OnScrollListener() {

            var onTop = false

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                super.onScrollStateChanged(recyclerView, newState)
                when (newState) {

                    RecyclerView.SCROLL_STATE_DRAGGING -> {
                        onTop = !recyclerView.canScrollVertically(-1)
                        if (onTop)
                            binding.search.hideKeyboard()
                    }

                    RecyclerView.SCROLL_STATE_IDLE -> {
                        if (!recyclerView.canScrollVertically(1))
                            binding.search.hideKeyboard()
                        else if (!recyclerView.canScrollVertically(-1))
                            if (!onTop && isRemoving.not())
                                binding.search.showKeyboard(prefs.autoShowKeyboard)
                    }
                }
            }
        }
    }

    private fun checkMessageAndExit() {
        findNavController().popBackStack()
        if (flag == Constants.FLAG_LAUNCH_APP)
            viewModel.checkForMessages.call()
    }

    override fun onStart() {
        super.onStart()
        binding.search.showKeyboard(prefs.autoShowKeyboard)
        if (flag == Constants.FLAG_LAUNCH_APP) {
            ClipboardWatcher.captureNow(requireContext())
            startCollectingClipboard()
        }
    }

    private fun startCollectingClipboard() {
        clipboardCollectJob?.cancel()
        clipboardCollectJob = viewLifecycleOwner.lifecycleScope.launch {
            ClipboardDatabase.getInstance(requireContext()).clipboardDao().observeAll()
                .collectLatest { rows ->
                    adapter.clipboardEntries = rows.map {
                        SearchResult.ClipboardItem(id = it.id, text = it.text, timestamp = it.timestamp)
                    }
                }
        }
    }

    private fun enterClipboardMode() {
        binding.search.setQuery("", false)
        adapter.clipboardMode = true
        binding.search.queryHint = "Search clipboard"
    }

    private fun exitClipboardMode() {
        adapter.clipboardMode = false
        binding.search.setQuery("", false)
        binding.search.queryHint = if (flag == Constants.FLAG_HIDDEN_APPS)
            getString(R.string.hidden_apps) else null
    }

    private fun copyClipboardItem(text: String) {
        val cm = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("clip", text))
        val preview = text.replace('\n', ' ').trim().take(40)
        requireContext().showToast("Copied: $preview")
    }

    override fun onStop() {
        binding.search.hideKeyboard()
        super.onStop()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

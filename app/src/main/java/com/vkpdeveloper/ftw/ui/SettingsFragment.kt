package com.vkpdeveloper.ftw.ui

import android.animation.ValueAnimator
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.RenderEffect
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.BudgetData
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.FixedPayment
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.databinding.FragmentSettingsBinding
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.finance.BudgetReminderScheduler
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import com.vkpdeveloper.ftw.finance.spents.CategorySum
import com.vkpdeveloper.ftw.finance.spents.MerchantSum
import com.vkpdeveloper.ftw.finance.spents.SpentsCalendar
import com.vkpdeveloper.ftw.finance.spents.SpentsDao
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.finance.spents.SpentsSyncWorker
import com.vkpdeveloper.ftw.helper.HealthSteps
import com.vkpdeveloper.ftw.helper.animateAlpha
import com.vkpdeveloper.ftw.helper.appUsagePermissionGranted
import com.vkpdeveloper.ftw.helper.getColorFromAttr
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.helper.isDarkThemeOn
import com.vkpdeveloper.ftw.helper.isFtwDefault
import com.vkpdeveloper.ftw.helper.openUrl
import com.vkpdeveloper.ftw.helper.setPlainWallpaper
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.listener.DeviceAdmin
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToLong

class SettingsFragment : Fragment(), View.OnClickListener, View.OnLongClickListener {

    private lateinit var prefs: Prefs
    private lateinit var viewModel: MainViewModel
    private lateinit var deviceManager: DevicePolicyManager
    private lateinit var componentName: ComponentName

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    private val moneyLogDirectoryLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        android.util.Log.i("FTW-ROOT", "launcher callback uri=$uri binding=${_binding != null}")
        val ctx = context ?: run {
            android.util.Log.w("FTW-ROOT", "no context on callback — aborting")
            return@registerForActivityResult
        }
        if (uri == null) {
            ctx.showToast("DBG: picker returned null uri")
            return@registerForActivityResult
        }
        ctx.showToast("DBG: got uri=$uri")
        persistMoneyLogDirectory(uri)
    }

    private val fixedPayments = mutableListOf<FixedPayment>()

    private val privacyViews = mutableListOf<View>()
    private var currentBlurRadius = 0f
    private var privacyAnimator: ValueAnimator? = null

    private lateinit var spentsDao: SpentsDao
    private var selectedWeekStart: String = SpentsCalendar.thisWeekStart()
    private val spentsJobs = mutableListOf<Job>()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            enableBudgetReminder()
        } else {
            requireContext().showToast(getString(R.string.budget_reminder_disabled))
        }
    }

    private val healthPermissionLauncher = registerForActivityResult(
        androidx.health.connect.client.PermissionController.createRequestPermissionResultContract()
    ) { granted ->
        if (granted.containsAll(HealthSteps.READ_STEPS_PERMISSION)) {
            prefs.glanceShowSteps = true
        } else {
            prefs.glanceShowSteps = false
            requireContext().showToast("Steps needs Health Connect permission")
        }
        populateGlance()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null && ::prefs.isInitialized) populateMoneyLogDirectory()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = Prefs(requireContext())
        viewModel = activity?.run {
            ViewModelProvider(this)[MainViewModel::class.java]
        } ?: throw Exception("Invalid Activity")
        viewModel.isFtwDefault()

        deviceManager = requireContext().getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        componentName = ComponentName(requireContext(), DeviceAdmin::class.java)
        checkAdminPermission()

        binding.homeAppsNum.text = prefs.homeAppsNum.toString()
        populateProMessage()
        populateKeyboardText()
        populateScreenTimeOnOff()
        populateLockSettings()
        populateWallpaperText()
        populateAppThemeText()
        populateTextSize()
        populateAlignment()
        populateStatusBar()
        populateDateTime()
        populateSwipeApps()
        populateSwipeDownAction()
        populateMoneyLogDirectory()
        populatePrivacy()
        initClickListeners()
        initObservers()
        populateBudget()
        initBudgetClickListeners()
        initAccordion()
        initSpents()
        initGlance()
    }

    override fun onClick(view: View) {
        binding.appsNumSelectLayout.visibility = View.GONE
        binding.dateTimeSelectLayout.visibility = View.GONE
        binding.appThemeSelectLayout.visibility = View.GONE
        binding.swipeDownSelectLayout.visibility = View.GONE
        binding.textSizesLayout.visibility = View.GONE
        if (view.id != R.id.alignmentBottom)
            binding.alignmentSelectLayout.visibility = View.GONE

        when (view.id) {
            R.id.moneyLogDirectory -> {
                android.util.Log.i("FTW-ROOT", "launching standalone picker activity")
                startActivity(
                    Intent(requireContext(), com.vkpdeveloper.ftw.finance.MoneyLogDirectoryPickerActivity::class.java)
                )
            }
            R.id.spentsRebuild -> rebuildSpentsDatabase()
            R.id.configRefresh -> refreshConfig()
            R.id.workflowsEntry -> findNavController()
                .navigate(R.id.action_settingsFragment_to_workflowListFragment)
            R.id.privacyToggle -> togglePrivacy()
            R.id.screenTimeOnOff -> viewModel.showDialog.postValue(Constants.Dialog.DIGITAL_WELLBEING)
            R.id.toggleLock -> toggleLockMode()
            R.id.autoShowKeyboard -> toggleKeyboardText()
            R.id.homeAppsNum -> binding.appsNumSelectLayout.visibility = View.VISIBLE
            R.id.dailyWallpaperUrl -> requireContext().openUrl(prefs.dailyWallpaperUrl)
            R.id.dailyWallpaper -> toggleDailyWallpaperUpdate()
            R.id.alignment -> binding.alignmentSelectLayout.visibility = View.VISIBLE
            R.id.alignmentLeft -> viewModel.updateHomeAlignment(Gravity.START)
            R.id.alignmentCenter -> viewModel.updateHomeAlignment(Gravity.CENTER)
            R.id.alignmentRight -> viewModel.updateHomeAlignment(Gravity.END)
            R.id.alignmentBottom -> updateHomeBottomAlignment()
            R.id.statusBar -> toggleStatusBar()
            R.id.dateTime -> binding.dateTimeSelectLayout.visibility = View.VISIBLE
            R.id.dateTimeOn -> toggleDateTime(Constants.DateTime.ON)
            R.id.dateTimeOff -> toggleDateTime(Constants.DateTime.OFF)
            R.id.dateOnly -> toggleDateTime(Constants.DateTime.DATE_ONLY)
            R.id.appThemeText -> binding.appThemeSelectLayout.visibility = View.VISIBLE
            R.id.themeLight -> updateTheme(AppCompatDelegate.MODE_NIGHT_NO)
            R.id.themeDark -> updateTheme(AppCompatDelegate.MODE_NIGHT_YES)
            R.id.themeSystem -> updateTheme(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            R.id.textSizeValue -> binding.textSizesLayout.visibility = View.VISIBLE
            R.id.actionAccessibility -> openAccessibilityService()
            R.id.closeAccessibility -> toggleAccessibilityVisibility(false)
            R.id.notWorking -> requireContext().openUrl(Constants.URL_DOUBLE_TAP)

            R.id.maxApps0 -> updateHomeAppsNum(0)
            R.id.maxApps1 -> updateHomeAppsNum(1)
            R.id.maxApps2 -> updateHomeAppsNum(2)
            R.id.maxApps3 -> updateHomeAppsNum(3)
            R.id.maxApps4 -> updateHomeAppsNum(4)
            R.id.maxApps5 -> updateHomeAppsNum(5)
            R.id.maxApps6 -> updateHomeAppsNum(6)
            R.id.maxApps7 -> updateHomeAppsNum(7)
            R.id.maxApps8 -> updateHomeAppsNum(8)

            R.id.textSize1 -> updateTextSizeScale(Constants.TextSize.ONE)
            R.id.textSize2 -> updateTextSizeScale(Constants.TextSize.TWO)
            R.id.textSize3 -> updateTextSizeScale(Constants.TextSize.THREE)
            R.id.textSize4 -> updateTextSizeScale(Constants.TextSize.FOUR)
            R.id.textSize5 -> updateTextSizeScale(Constants.TextSize.FIVE)
            R.id.textSize6 -> updateTextSizeScale(Constants.TextSize.SIX)
            R.id.textSize7 -> updateTextSizeScale(Constants.TextSize.SEVEN)

            R.id.swipeLeftApp -> showAppListIfEnabled(Constants.FLAG_SET_SWIPE_LEFT_APP)
            R.id.swipeRightApp -> showAppListIfEnabled(Constants.FLAG_SET_SWIPE_RIGHT_APP)
            R.id.swipeDownAction -> binding.swipeDownSelectLayout.visibility = View.VISIBLE
            R.id.notifications -> updateSwipeDownAction(Constants.SwipeDownAction.NOTIFICATIONS)
            R.id.search -> updateSwipeDownAction(Constants.SwipeDownAction.SEARCH)

        }
    }

    override fun onLongClick(view: View): Boolean {
        when (view.id) {
            R.id.alignment -> {
                prefs.appLabelAlignment = prefs.homeAlignment
                findNavController().navigate(R.id.action_settingsFragment_to_appListFragment)
                requireContext().showToast(getString(R.string.alignment_changed))
            }

            R.id.dailyWallpaper -> removeWallpaper()
            R.id.appThemeText -> {
                binding.appThemeSelectLayout.visibility = View.VISIBLE
                binding.themeSystem.visibility = View.VISIBLE
            }

            R.id.swipeLeftApp -> toggleSwipeLeft()
            R.id.swipeRightApp -> toggleSwipeRight()
            R.id.toggleLock -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            R.id.configRefresh -> findNavController()
                .navigate(R.id.action_settingsFragment_to_workflowListFragment)
        }
        return true
    }

    private fun initClickListeners() {
        binding.scrollLayout.setOnClickListener(this)
        binding.moneyLogDirectory.setOnClickListener(this)
        binding.configRefresh.setOnClickListener(this)
        binding.workflowsEntry.setOnClickListener(this)
        binding.privacyToggle.setOnClickListener(this)
        binding.spentsRebuild.setOnClickListener(this)
        binding.autoShowKeyboard.setOnClickListener(this)
        binding.toggleLock.setOnClickListener(this)
        binding.homeAppsNum.setOnClickListener(this)
        binding.screenTimeOnOff.setOnClickListener(this)
        binding.dailyWallpaperUrl.setOnClickListener(this)
        binding.dailyWallpaper.setOnClickListener(this)
        binding.alignment.setOnClickListener(this)
        binding.alignmentLeft.setOnClickListener(this)
        binding.alignmentCenter.setOnClickListener(this)
        binding.alignmentRight.setOnClickListener(this)
        binding.alignmentBottom.setOnClickListener(this)
        binding.statusBar.setOnClickListener(this)
        binding.dateTime.setOnClickListener(this)
        binding.dateTimeOn.setOnClickListener(this)
        binding.dateTimeOff.setOnClickListener(this)
        binding.dateOnly.setOnClickListener(this)
        binding.swipeLeftApp.setOnClickListener(this)
        binding.swipeRightApp.setOnClickListener(this)
        binding.swipeDownAction.setOnClickListener(this)
        binding.search.setOnClickListener(this)
        binding.notifications.setOnClickListener(this)
        binding.appThemeText.setOnClickListener(this)
        binding.themeLight.setOnClickListener(this)
        binding.themeDark.setOnClickListener(this)
        binding.themeSystem.setOnClickListener(this)
        binding.textSizeValue.setOnClickListener(this)
        binding.actionAccessibility.setOnClickListener(this)
        binding.closeAccessibility.setOnClickListener(this)
        binding.notWorking.setOnClickListener(this)

        binding.maxApps0.setOnClickListener(this)
        binding.maxApps1.setOnClickListener(this)
        binding.maxApps2.setOnClickListener(this)
        binding.maxApps3.setOnClickListener(this)
        binding.maxApps4.setOnClickListener(this)
        binding.maxApps5.setOnClickListener(this)
        binding.maxApps6.setOnClickListener(this)
        binding.maxApps7.setOnClickListener(this)
        binding.maxApps8.setOnClickListener(this)

        binding.textSize1.setOnClickListener(this)
        binding.textSize2.setOnClickListener(this)
        binding.textSize3.setOnClickListener(this)
        binding.textSize4.setOnClickListener(this)
        binding.textSize5.setOnClickListener(this)
        binding.textSize6.setOnClickListener(this)
        binding.textSize7.setOnClickListener(this)

        binding.dailyWallpaper.setOnLongClickListener(this)
        binding.alignment.setOnLongClickListener(this)
        binding.appThemeText.setOnLongClickListener(this)
        binding.swipeLeftApp.setOnLongClickListener(this)
        binding.swipeRightApp.setOnLongClickListener(this)
        binding.toggleLock.setOnLongClickListener(this)
        binding.configRefresh.setOnLongClickListener(this)
    }

    private fun initObservers() {
        if (prefs.firstSettingsOpen) {
            viewModel.showDialog.postValue(Constants.Dialog.ABOUT)
            prefs.firstSettingsOpen = false
        }
        viewModel.isFtwDefault.observe(viewLifecycleOwner) {
            if (it) {
                prefs.toShowHintCounter += 1
            }
        }
        viewModel.homeAppAlignment.observe(viewLifecycleOwner) {
            populateAlignment()
        }
        viewModel.updateSwipeApps.observe(viewLifecycleOwner) {
            populateSwipeApps()
        }
    }

    private fun toggleSwipeLeft() {
        prefs.swipeLeftEnabled = !prefs.swipeLeftEnabled
        if (prefs.swipeLeftEnabled) {
            binding.swipeLeftApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColor))
            requireContext().showToast(getString(R.string.swipe_left_app_enabled))
        } else {
            binding.swipeLeftApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
            requireContext().showToast(getString(R.string.swipe_left_app_disabled))
        }
    }

    private fun toggleSwipeRight() {
        prefs.swipeRightEnabled = !prefs.swipeRightEnabled
        if (prefs.swipeRightEnabled) {
            binding.swipeRightApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColor))
            requireContext().showToast(getString(R.string.swipe_right_app_enabled))
        } else {
            binding.swipeRightApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
            requireContext().showToast(getString(R.string.swipe_right_app_disabled))
        }
    }

    private fun toggleStatusBar() {
        prefs.showStatusBar = !prefs.showStatusBar
        populateStatusBar()
    }

    private fun persistMoneyLogDirectory(uri: Uri) {
        val ctx = requireContext()
        android.util.Log.i("FTW-ROOT", "persist start uri=$uri")
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            ctx.contentResolver.takePersistableUriPermission(uri, flags)
            android.util.Log.i("FTW-ROOT", "takePersistableUriPermission ok")
        } catch (e: SecurityException) {
            android.util.Log.e("FTW-ROOT", "takePersistableUriPermission SecurityException", e)
            ctx.showToast("DBG: SecurityException: ${e.message}")
            return
        } catch (e: Exception) {
            android.util.Log.e("FTW-ROOT", "takePersistableUriPermission other ex", e)
            ctx.showToast("DBG: persist ex: ${e.message}")
            return
        }
        val persisted = ctx.contentResolver.persistedUriPermissions.map { it.uri.toString() }
        android.util.Log.i("FTW-ROOT", "persistedUriPermissions=$persisted")
        MoneyLogRepository(ctx).ensureFinanceDirectory(uri)
            .onSuccess {
                android.util.Log.i("FTW-ROOT", "ensureFinanceDirectory success — writing prefs")
                prefs.moneyLogDirectoryUri = uri.toString()
                val readBack = prefs.moneyLogDirectoryUri
                android.util.Log.i("FTW-ROOT", "prefs readback='$readBack' blank=${readBack.isBlank()}")
                populateMoneyLogDirectory()
                ctx.showToast("DBG: root saved (readback blank=${readBack.isBlank()})")
                viewLifecycleOwner.lifecycleScope.launch {
                    AppConfigStore.ensureExists(ctx)
                }
            }
            .onFailure {
                android.util.Log.e("FTW-ROOT", "ensureFinanceDirectory failed", it)
                prefs.moneyLogDirectoryUri = ""
                populateMoneyLogDirectory()
                ctx.showToast("DBG: ensureDir failed: ${it.message}")
            }
    }

    private fun populateMoneyLogDirectory() {
        binding.moneyLogDirectoryStatus.text = if (prefs.moneyLogDirectoryUri.isBlank()) "Select" else "Selected"
    }

    private fun rebuildSpentsDatabase() {
        val freshPrefs = Prefs(requireContext())
        val viaField = prefs.moneyLogDirectoryUri
        val viaFresh = freshPrefs.moneyLogDirectoryUri
        val grants = requireContext().contentResolver.persistedUriPermissions.map { it.uri.toString() }
        android.util.Log.i("FTW-ROOT", "rebuild click field='$viaField' fresh='$viaFresh' grants=$grants")
        if (viaField.isBlank()) {
            requireContext().showToast(
                "DBG rebuild: field='${viaField}' fresh='${viaFresh}' grants=${grants.size}"
            )
            return
        }
        viewModel.rebuildSpentsDatabase()
        requireContext().showToast("Rebuilding…")
    }

    private fun refreshConfig() {
        if (prefs.moneyLogDirectoryUri.isBlank()) {
            requireContext().showToast("Set root first")
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val ctx = requireContext()
            val config = AppConfigStore.refresh(ctx)
            if (config == null) {
                ctx.showToast("config.json not found — set Root then try again")
                return@launch
            }
            ctx.showToast("Config reloaded")
            // Theme/text-size changes need a full activity recreate to apply.
            requireActivity().recreate()
        }
    }

    private fun initAccordion() {
        val sections = listOf(
            Triple(binding.systemHeader, binding.systemContent, binding.systemIndicator),
            Triple(binding.spentsHeader, binding.spentsContent, binding.spentsIndicator),
            Triple(binding.budgetHeader, binding.budgetContent, binding.budgetIndicator),
            Triple(binding.homeHeader, binding.homeContent, binding.homeIndicator),
            Triple(binding.glanceHeader, binding.glanceContent, binding.glanceIndicator),
            Triple(binding.appearanceHeader, binding.appearanceContent, binding.appearanceIndicator),
            Triple(binding.gesturesHeader, binding.gesturesContent, binding.gesturesIndicator),
        )
        sections.forEach { (header, content, indicator) ->
            indicator.text = if (content.isVisible) "−" else "+"
            header.setOnClickListener { toggleAccordion(content, indicator) }
        }
    }

    private fun toggleAccordion(content: View, indicator: TextView) {
        val open = content.isVisible
        content.isVisible = !open
        indicator.text = if (open) "+" else "−"
    }

    // ----------------------------------------------------------------------------------
    // Spents (daily / weekly view)
    // ----------------------------------------------------------------------------------

    private fun initSpents() {
        spentsDao = SpentsDatabase.getInstance(requireContext()).spentsDao()
        binding.spentsWeekPrev.setOnClickListener { shiftSelectedWeek(-1) }
        binding.spentsWeekNext.setOnClickListener { shiftSelectedWeek(1) }
        kickoffSpentsSync()
        observeToday()
        bindSelectedWeek()
    }

    private fun kickoffSpentsSync() {
        if (prefs.moneyLogDirectoryUri.isBlank()) return
        val request = OneTimeWorkRequestBuilder<SpentsSyncWorker>().build()
        WorkManager.getInstance(requireContext()).enqueueUniqueWork(
            "SPENTS_SYNC_KICKOFF",
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private fun observeToday() {
        viewLifecycleOwner.lifecycleScope.launch {
            spentsDao.observeDailySpend(SpentsCalendar.today()).collect { total ->
                binding.spentsTodayValue.text = formatAmount(total)
            }
        }
    }

    private fun shiftSelectedWeek(weeks: Int) {
        selectedWeekStart = SpentsCalendar.shiftWeek(selectedWeekStart, weeks)
        bindSelectedWeek()
    }

    private fun bindSelectedWeek() {
        binding.spentsWeekRange.text = SpentsCalendar.formatRange(selectedWeekStart)
        spentsJobs.forEach { it.cancel() }
        spentsJobs.clear()
        spentsJobs += viewLifecycleOwner.lifecycleScope.launch {
            spentsDao.observeWeeklySpend(selectedWeekStart).collect { total ->
                binding.spentsWeekValue.text = formatAmount(total)
            }
        }
        spentsJobs += viewLifecycleOwner.lifecycleScope.launch {
            spentsDao.observeWeeklyByMerchant(selectedWeekStart).collect { rows ->
                renderMerchantRows(rows)
            }
        }
        spentsJobs += viewLifecycleOwner.lifecycleScope.launch {
            spentsDao.observeWeeklyByCategory(selectedWeekStart).collect { rows ->
                renderCategoryRows(rows)
            }
        }
    }

    private fun renderMerchantRows(rows: List<MerchantSum>) {
        val container = binding.spentsMerchantContainer
        container.removeAllViews()
        if (rows.isEmpty()) {
            container.addView(buildEmptyHint())
            return
        }
        rows.take(SPENTS_BREAKDOWN_LIMIT).forEach { row ->
            container.addView(buildBreakdownLine(row.merchant.ifBlank { "—" }, row.total))
        }
    }

    private fun renderCategoryRows(rows: List<CategorySum>) {
        val container = binding.spentsCategoryContainer
        container.removeAllViews()
        if (rows.isEmpty()) {
            container.addView(buildEmptyHint())
            return
        }
        rows.take(SPENTS_BREAKDOWN_LIMIT).forEach { row ->
            container.addView(buildBreakdownLine(row.category.ifBlank { "—" }, row.total))
        }
    }

    private fun buildBreakdownLine(label: String, amount: Double): View {
        val row = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2) }
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val labelView = TextView(requireContext(), null, 0, R.style.TextSmall).apply {
            text = label
            setTextColor(requireContext().getColorFromAttr(R.attr.primaryColor))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val amountView = TextView(requireContext(), null, 0, R.style.TextSmallBold).apply {
            text = formatAmount(amount)
            setTextColor(requireContext().getColorFromAttr(R.attr.primaryColor))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(12) }
        }
        row.addView(labelView)
        row.addView(amountView)
        markPrivacyValue(amountView)
        return row
    }

    private fun buildEmptyHint(): View = TextView(requireContext()).apply {
        text = "—"
        setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
        textSize = 13f
        setPadding(dp(8), dp(4), dp(8), dp(4))
    }

    companion object {
        private const val SPENTS_BREAKDOWN_LIMIT = 8
        private const val PRIVACY_BLUR_RADIUS = 18f
        private const val PRIVACY_PADDING_H_DP = 10
        private const val PRIVACY_PADDING_V_DP = 4
        private val PRIVACY_TAG = Any()
    }

    private fun populateStatusBar() {
        if (prefs.showStatusBar) {
            showStatusBar()
            binding.statusBar.text = getString(R.string.on)
        } else {
            hideStatusBar()
            binding.statusBar.text = getString(R.string.off)
        }
    }

    private fun toggleDateTime(selected: Int) {
        prefs.dateTimeVisibility = selected
        populateDateTime()
        viewModel.toggleDateTime()
    }

    private fun populateDateTime() {
        binding.dateTime.text = getString(
            when (prefs.dateTimeVisibility) {
                Constants.DateTime.DATE_ONLY -> R.string.date
                Constants.DateTime.ON -> R.string.on
                else -> R.string.off
            }
        )
    }

    private fun showStatusBar() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            requireActivity().window.insetsController?.show(WindowInsets.Type.statusBars())
        else
            @Suppress("DEPRECATION", "InlinedApi")
            requireActivity().window.decorView.apply {
                systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            }
    }

    private fun hideStatusBar() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            requireActivity().window.insetsController?.hide(WindowInsets.Type.statusBars())
        else {
            @Suppress("DEPRECATION")
            requireActivity().window.decorView.apply {
                systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE or View.SYSTEM_UI_FLAG_FULLSCREEN
            }
        }
    }

    private fun checkAdminPermission() {
        val isAdmin: Boolean = deviceManager.isAdminActive(componentName)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P)
            prefs.lockModeOn = isAdmin
    }

    private fun toggleAccessibilityVisibility(show: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            binding.notWorking.visibility = View.VISIBLE
        if (isAccessServiceEnabled(requireContext()))
            binding.actionAccessibility.text = getString(R.string.disable)
        binding.accessibilityLayout.isVisible = show
        binding.scrollView.animateAlpha(if (show) 0.5f else 1f)
    }

    private fun openAccessibilityService() {
        toggleAccessibilityVisibility(false)
        // prefs.lockModeOn = true
        populateLockSettings()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun toggleLockMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            toggleAccessibilityVisibility(true)
            if (prefs.lockModeOn) {
                prefs.lockModeOn = false
                removeActiveAdmin()
            }
        } else {
            val isAdmin: Boolean = deviceManager.isAdminActive(componentName)
            if (isAdmin) {
                removeActiveAdmin("Admin permission removed.")
                prefs.lockModeOn = false
            } else {
                val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, componentName)
                intent.putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    getString(R.string.admin_permission_message)
                )
                requireActivity().startActivityForResult(intent, Constants.REQUEST_CODE_ENABLE_ADMIN)
            }
        }
        populateLockSettings()
    }

    private fun removeActiveAdmin(toastMessage: String? = null) {
        try {
            deviceManager.removeActiveAdmin(componentName) // for backward compatibility
            requireContext().showToast(toastMessage)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun removeWallpaper() {
        setPlainWallpaper(requireContext(), android.R.color.black)
        if (!prefs.dailyWallpaper) return
        prefs.dailyWallpaper = false
        populateWallpaperText()
        viewModel.cancelWallpaperWorker()
    }

    private fun toggleDailyWallpaperUpdate() {
        if (prefs.dailyWallpaper.not() && viewModel.isFtwDefault.value == false) {
            requireContext().showToast(R.string.set_as_default_launcher_first)
            return
        }
        prefs.dailyWallpaper = !prefs.dailyWallpaper
        populateWallpaperText()
        if (prefs.dailyWallpaper) {
            viewModel.setWallpaperWorker()
            showWallpaperToasts()
        } else viewModel.cancelWallpaperWorker()
    }

    private fun showWallpaperToasts() {
        if (isFtwDefault(requireContext()))
            requireContext().showToast(getString(R.string.your_wallpaper_will_update_shortly))
        else
            requireContext().showToast(getString(R.string.olauncher_is_not_default_launcher), Toast.LENGTH_LONG)
    }

    private fun updateHomeAppsNum(num: Int) {
        binding.homeAppsNum.text = num.toString()
        binding.appsNumSelectLayout.visibility = View.GONE
        prefs.homeAppsNum = num
        viewModel.refreshHome(true)
    }

    private fun updateTextSizeScale(sizeScale: Float) {
        if (prefs.textSizeScale == sizeScale) return
        prefs.textSizeScale = sizeScale
        requireActivity().recreate()
    }

    private fun toggleKeyboardText() {
        if (prefs.autoShowKeyboard && prefs.keyboardMessageShown.not()) {
            viewModel.showDialog.postValue(Constants.Dialog.KEYBOARD)
            prefs.keyboardMessageShown = true
        } else {
            prefs.autoShowKeyboard = !prefs.autoShowKeyboard
            populateKeyboardText()
        }
    }

    private fun updateTheme(appTheme: Int) {
        if (AppCompatDelegate.getDefaultNightMode() == appTheme) return
        prefs.appTheme = appTheme
        populateAppThemeText(appTheme)
        setAppTheme(appTheme)
    }

    private fun setAppTheme(theme: Int) {
        if (AppCompatDelegate.getDefaultNightMode() == theme) return
        if (prefs.dailyWallpaper) {
            setPlainWallpaper(theme)
            viewModel.setWallpaperWorker()
        }
        requireActivity().recreate()
    }

    private fun setPlainWallpaper(appTheme: Int) {
        when (appTheme) {
            AppCompatDelegate.MODE_NIGHT_YES -> setPlainWallpaper(requireContext(), android.R.color.black)
            AppCompatDelegate.MODE_NIGHT_NO -> setPlainWallpaper(requireContext(), android.R.color.white)
            else -> {
                if (requireContext().isDarkThemeOn())
                    setPlainWallpaper(requireContext(), android.R.color.black)
                else setPlainWallpaper(requireContext(), android.R.color.white)
            }
        }
    }

    private fun populateAppThemeText(appTheme: Int = prefs.appTheme) {
        when (appTheme) {
            AppCompatDelegate.MODE_NIGHT_YES -> binding.appThemeText.text = getString(R.string.dark)
            AppCompatDelegate.MODE_NIGHT_NO -> binding.appThemeText.text = getString(R.string.light)
            else -> binding.appThemeText.text = getString(R.string.system_default)
        }
    }

    private fun populateTextSize() {
        binding.textSizeValue.text = when (prefs.textSizeScale) {
            Constants.TextSize.ONE -> 1
            Constants.TextSize.TWO -> 2
            Constants.TextSize.THREE -> 3
            Constants.TextSize.FOUR -> 4
            Constants.TextSize.FIVE -> 5
            Constants.TextSize.SIX -> 6
            Constants.TextSize.SEVEN -> 7
            else -> "--"
        }.toString()
    }

    private fun populateScreenTimeOnOff() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (requireContext().appUsagePermissionGranted()) binding.screenTimeOnOff.text = getString(R.string.on)
            else binding.screenTimeOnOff.text = getString(R.string.off)
        } else binding.screenTimeLayout.visibility = View.GONE
    }

    private fun populateKeyboardText() {
        if (prefs.autoShowKeyboard) binding.autoShowKeyboard.text = getString(R.string.on)
        else binding.autoShowKeyboard.text = getString(R.string.off)
    }

    private fun populateWallpaperText() {
        if (prefs.dailyWallpaper) binding.dailyWallpaper.text = getString(R.string.on)
        else binding.dailyWallpaper.text = getString(R.string.off)
    }

    private fun updateHomeBottomAlignment() {
        prefs.homeBottomAlignment = !prefs.homeBottomAlignment
        populateAlignment()
        viewModel.updateHomeAlignment(prefs.homeAlignment)
    }

    private fun populateAlignment() {
        when (prefs.homeAlignment) {
            Gravity.START -> binding.alignment.text = getString(R.string.left)
            Gravity.CENTER -> binding.alignment.text = getString(R.string.center)
            Gravity.END -> binding.alignment.text = getString(R.string.right)
        }
        binding.alignmentBottom.text = if (prefs.homeBottomAlignment)
            getString(R.string.bottom_on)
        else getString(R.string.bottom_off)
    }

    private fun populateLockSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            binding.toggleLock.text = getString(
                if (isAccessServiceEnabled(requireContext())) R.string.on
                else R.string.off
            )
        } else {
            binding.toggleLock.text = getString(
                if (prefs.lockModeOn) R.string.on
                else R.string.off
            )
        }
    }

    private fun populateSwipeDownAction() {
        binding.swipeDownAction.text = when (prefs.swipeDownAction) {
            Constants.SwipeDownAction.NOTIFICATIONS -> getString(R.string.notifications)
            else -> getString(R.string.search)
        }
    }

    private fun updateSwipeDownAction(swipeDownFor: Int) {
        if (prefs.swipeDownAction == swipeDownFor) return
        prefs.swipeDownAction = swipeDownFor
        populateSwipeDownAction()
    }

    private fun populateSwipeApps() {
        binding.swipeLeftApp.text = prefs.appNameSwipeLeft
        binding.swipeRightApp.text = prefs.appNameSwipeRight
        if (!prefs.swipeLeftEnabled)
            binding.swipeLeftApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
        if (!prefs.swipeRightEnabled)
            binding.swipeRightApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
    }

//    private fun populateDigitalWellbeing() {
//        binding.digitalWellbeing.isVisible = requireContext().isPackageInstalled(Constants.DIGITAL_WELLBEING_PACKAGE_NAME).not()
//                && requireContext().isPackageInstalled(Constants.DIGITAL_WELLBEING_SAMSUNG_PACKAGE_NAME).not()
//                && prefs.hideDigitalWellbeing.not()
//    }

    private fun showAppListIfEnabled(flag: Int) {
        if ((flag == Constants.FLAG_SET_SWIPE_LEFT_APP) and !prefs.swipeLeftEnabled) {
            requireContext().showToast(getString(R.string.long_press_to_enable))
            return
        }
        if ((flag == Constants.FLAG_SET_SWIPE_RIGHT_APP) and !prefs.swipeRightEnabled) {
            requireContext().showToast(getString(R.string.long_press_to_enable))
            return
        }
        viewModel.getAppList(true)
        findNavController().navigate(
            R.id.action_settingsFragment_to_appListFragment,
            bundleOf(Constants.Key.FLAG to flag)
        )
    }

    private fun populateProMessage() {
        if (prefs.proMessageShown.not() && prefs.userState == Constants.UserState.SHARE) {
            prefs.proMessageShown = true
            viewModel.showDialog.postValue(Constants.Dialog.PRO_MESSAGE)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    override fun onDestroy() {
        viewModel.checkForMessages.call()
        super.onDestroy()
    }

    // ----------------------------------------------------------------------------------
    // Budget planning
    // ----------------------------------------------------------------------------------

    private fun initBudgetClickListeners() {
        binding.budgetIncomeRow.setOnClickListener {
            showAmountDialog(getString(R.string.budget_income), prefs.budgetIncome) { newValue ->
                prefs.budgetIncome = newValue
                populateBudget()
            }
        }
        binding.budgetInvestmentRow.setOnClickListener {
            showAmountDialog(getString(R.string.budget_investment), prefs.budgetInvestment) { newValue ->
                prefs.budgetInvestment = newValue
                populateBudget()
            }
        }
        binding.budgetRentRow.setOnClickListener {
            showAmountDialog(getString(R.string.budget_rent), prefs.budgetRent) { newValue ->
                prefs.budgetRent = newValue
                populateBudget()
            }
        }
        binding.budgetAddFixedPayment.setOnClickListener {
            showFixedPaymentDialog(existing = null)
        }
        binding.budgetReminderRow.setOnClickListener {
            toggleBudgetReminder()
        }
        binding.budgetReminderDayRow.setOnClickListener {
            showReminderDayDialog()
        }
    }

    private fun populateBudget() {
        fixedPayments.clear()
        fixedPayments.addAll(BudgetData.fixedPaymentsFromJson(prefs.budgetFixedPaymentsJson))

        binding.budgetIncomeValue.text = formatAmount(prefs.budgetIncome)
        binding.budgetInvestmentValue.text = formatAmount(prefs.budgetInvestment)
        binding.budgetRentValue.text = formatAmount(prefs.budgetRent)

        populateFixedPaymentRows()
        populateMoneyLeftAndChart()
        populateBudgetReminder()
    }

    private fun populateFixedPaymentRows() {
        val container = binding.budgetFixedPaymentsContainer
        container.removeAllViews()
        if (fixedPayments.isEmpty()) {
            val hint = TextView(requireContext()).apply {
                text = getString(R.string.budget_long_press_to_remove)
                setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
                textSize = 13f
                setPadding(dp(8), dp(4), dp(8), dp(4))
            }
            container.addView(hint)
            return
        }
        fixedPayments.forEach { payment ->
            container.addView(buildFixedPaymentRow(payment))
        }
    }

    private fun buildFixedPaymentRow(payment: FixedPayment): View {
        val income = prefs.budgetIncome
        val row = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
            }
            setPadding(dp(8), dp(6), dp(8), dp(6))
            isClickable = true
            isFocusable = true
        }
        val labelView = TextView(
            requireContext(), null, 0, R.style.TextSmall
        ).apply {
            text = payment.label.ifBlank { "—" }
            setTextColor(requireContext().getColorFromAttr(R.attr.primaryColor))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val pctView = TextView(
            requireContext(), null, 0, R.style.TextSmallBold
        ).apply {
            text = pctOfIncomeText(payment.amount, income)
            setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans80))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
        }
        val spacer = android.widget.Space(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        val amountView = TextView(
            requireContext(), null, 0, R.style.TextSmallBold
        ).apply {
            text = formatAmount(payment.amount)
            setTextColor(requireContext().getColorFromAttr(R.attr.primaryColor))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(16)
            }
        }
        row.addView(labelView)
        row.addView(pctView)
        row.addView(spacer)
        row.addView(amountView)
        markPrivacyValue(pctView)
        markPrivacyValue(amountView)
        row.setOnClickListener { showFixedPaymentDialog(payment) }
        row.setOnLongClickListener {
            removeFixedPayment(payment)
            true
        }
        return row
    }

    private fun populateMoneyLeftAndChart() {
        val income = prefs.budgetIncome
        val investment = prefs.budgetInvestment
        val rent = prefs.budgetRent
        val fixedTotal = BudgetData.totalFixedPayments(fixedPayments)
        val left = income - investment - rent - fixedTotal
        binding.budgetMoneyLeftValue.text = formatAmount(left)

        // Inline percentages live next to each label. Income is the base
        // (always 100%) so it has no pct view; the rest are fractions of
        // income to make budgeting decisions easier to read at a glance.
        val safeIncome = if (income > 0.0) income else 0.0
        binding.budgetInvestmentPct.text = pctOfIncomeText(investment, safeIncome)
        binding.budgetRentPct.text = pctOfIncomeText(rent, safeIncome)
        binding.budgetMoneyLeftPct.text = pctOfIncomeText(left, safeIncome)
    }

    private fun pctOfIncomeText(value: Double, income: Double): String {
        if (income <= 0.0) return ""
        return formatPercent(value / income)
    }

    private fun populateBudgetReminder() {
        binding.budgetReminderToggle.text = getString(
            if (prefs.budgetReminderEnabled) R.string.on else R.string.off
        )
        binding.budgetReminderDayValue.text = prefs.budgetReminderDay.toString()
    }

    private fun toggleBudgetReminder() {
        if (prefs.budgetReminderEnabled) {
            prefs.budgetReminderEnabled = false
            BudgetReminderScheduler.cancel(requireContext())
            populateBudgetReminder()
            requireContext().showToast(getString(R.string.budget_reminder_disabled))
            return
        }
        // Turning on: ensure POST_NOTIFICATIONS permission on API 33+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                requireContext(),
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        enableBudgetReminder()
    }

    private fun enableBudgetReminder() {
        prefs.budgetReminderEnabled = true
        BudgetReminderScheduler.schedule(requireContext())
        populateBudgetReminder()
        requireContext().showToast(getString(R.string.budget_reminder_enabled))
    }

    private fun showAmountDialog(title: String, current: Double, onSave: (Double) -> Unit) {
        val input = EditText(requireContext()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = getString(R.string.budget_amount_hint)
            if (current > 0.0) setText(formatAmountForInput(current))
            setSelection(text.length)
        }
        val container = wrapInPadding(input)
        AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setView(container)
            .setPositiveButton(R.string.budget_save) { _, _ ->
                val value = input.text.toString().trim().toDoubleOrNull() ?: 0.0
                onSave(value.coerceAtLeast(0.0))
            }
            .setNegativeButton(R.string.budget_cancel, null)
            .show()
    }

    private fun showFixedPaymentDialog(existing: FixedPayment?) {
        val labelInput = EditText(requireContext()).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            hint = getString(R.string.budget_label_hint)
            existing?.let { setText(it.label) }
        }
        val amountInput = EditText(requireContext()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = getString(R.string.budget_amount_hint)
            existing?.let { if (it.amount > 0.0) setText(formatAmountForInput(it.amount)) }
        }
        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(0))
            addView(labelInput)
            addView(amountInput, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
        }
        val builder = AlertDialog.Builder(requireContext())
            .setTitle(if (existing == null) R.string.budget_add_fixed_payment else R.string.budget_save)
            .setView(container)
            .setPositiveButton(R.string.budget_save) { _, _ ->
                val label = labelInput.text.toString().trim()
                val amount = amountInput.text.toString().trim().toDoubleOrNull() ?: 0.0
                if (label.isBlank() || amount <= 0.0) {
                    requireContext().showToast(getString(R.string.budget_label_hint))
                    return@setPositiveButton
                }
                upsertFixedPayment(existing, label, amount)
            }
            .setNegativeButton(R.string.budget_cancel, null)
        if (existing != null) {
            builder.setNeutralButton(R.string.budget_remove) { _, _ ->
                removeFixedPayment(existing)
            }
        }
        builder.show()
    }

    private fun upsertFixedPayment(existing: FixedPayment?, label: String, amount: Double) {
        if (existing == null) {
            fixedPayments.add(
                FixedPayment(
                    id = System.currentTimeMillis(),
                    label = label,
                    amount = amount,
                )
            )
        } else {
            val index = fixedPayments.indexOfFirst { it.id == existing.id }
            if (index >= 0) {
                fixedPayments[index] = existing.copy(label = label, amount = amount)
            }
        }
        prefs.budgetFixedPaymentsJson = BudgetData.fixedPaymentsToJson(fixedPayments)
        populateBudget()
    }

    private fun removeFixedPayment(payment: FixedPayment) {
        fixedPayments.removeAll { it.id == payment.id }
        prefs.budgetFixedPaymentsJson = BudgetData.fixedPaymentsToJson(fixedPayments)
        populateBudget()
    }

    private fun showReminderDayDialog() {
        val picker = NumberPicker(requireContext()).apply {
            minValue = 1
            maxValue = 28
            value = prefs.budgetReminderDay.coerceIn(1, 28)
            wrapSelectorWheel = true
        }
        val container = wrapInPadding(picker)
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.budget_pick_day))
            .setView(container)
            .setPositiveButton(R.string.budget_save) { _, _ ->
                prefs.budgetReminderDay = picker.value
                populateBudgetReminder()
                if (prefs.budgetReminderEnabled) {
                    BudgetReminderScheduler.cancel(requireContext())
                    BudgetReminderScheduler.schedule(requireContext())
                }
            }
            .setNegativeButton(R.string.budget_cancel, null)
            .show()
    }

    private fun wrapInPadding(child: View): LinearLayout = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(0))
        addView(child)
    }

    private fun formatAmount(value: Double): String {
        if (value == 0.0) return "0"
        val rounded = value.roundToLong()
        // group with locale for readability; no currency symbol — keeps it minimal
        return NumberFormat.getNumberInstance(Locale.getDefault()).format(rounded)
    }

    private fun formatAmountForInput(value: Double): String {
        // plain digits — easier to edit
        val rounded = value.roundToLong()
        return rounded.toString()
    }

    private fun formatPercent(fraction: Double): String {
        val pct = (fraction * 100.0).roundToLong()
        return "$pct%"
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    // ----------------------------------------------------------------------------------
    // Privacy mode (local, not synced with config.json) — blurs all amounts/percents
    // ----------------------------------------------------------------------------------

    private fun populatePrivacy() {
        binding.privacyToggleStatus.text = getString(if (prefs.privacyMode) R.string.on else R.string.off)
        currentBlurRadius = if (prefs.privacyMode) PRIVACY_BLUR_RADIUS else 0f
        refreshPrivacyViews()
        privacyViews.forEach {
            expandPrivacyPadding(it)
            applyBlurToView(it, currentBlurRadius)
        }
    }

    private fun togglePrivacy() {
        prefs.privacyMode = !prefs.privacyMode
        binding.privacyToggleStatus.text = getString(if (prefs.privacyMode) R.string.on else R.string.off)
        animatePrivacy(prefs.privacyMode)
    }

    private fun refreshPrivacyViews() {
        privacyViews.clear()
        privacyViews += listOf(
            binding.spentsTodayValue,
            binding.spentsWeekValue,
            binding.budgetIncomeValue,
            binding.budgetInvestmentValue,
            binding.budgetInvestmentPct,
            binding.budgetRentValue,
            binding.budgetRentPct,
            binding.budgetMoneyLeftValue,
            binding.budgetMoneyLeftPct,
        )
        collectDynamicAmountViews(binding.spentsMerchantContainer)
        collectDynamicAmountViews(binding.spentsCategoryContainer)
        collectDynamicAmountViews(binding.budgetFixedPaymentsContainer)
    }

    private fun collectDynamicAmountViews(container: ViewGroup) {
        for (i in 0 until container.childCount) {
            val row = container.getChildAt(i) as? ViewGroup ?: continue
            for (j in 0 until row.childCount) {
                val child = row.getChildAt(j)
                if (child.getTag(R.id.privacy_value_tag) == PRIVACY_TAG) privacyViews.add(child)
            }
        }
    }

    private fun markPrivacyValue(view: View) {
        view.setTag(R.id.privacy_value_tag, PRIVACY_TAG)
        expandPrivacyPadding(view)
        applyBlurToView(view, currentBlurRadius)
    }

    private fun expandPrivacyPadding(view: View) {
        if (view.getTag(R.id.privacy_padding_tag) == PRIVACY_TAG) return
        view.setTag(R.id.privacy_padding_tag, PRIVACY_TAG)
        val hx = dp(PRIVACY_PADDING_H_DP)
        val vy = dp(PRIVACY_PADDING_V_DP)
        view.setPaddingRelative(
            view.paddingStart + hx,
            view.paddingTop + vy,
            view.paddingEnd + hx,
            view.paddingBottom + vy,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Blur extends past the view's draw bounds; keep parents from clipping it.
            var parent = view.parent
            while (parent is ViewGroup) {
                parent.clipChildren = false
                parent.clipToPadding = false
                parent = parent.parent
            }
        }
    }

    private fun applyBlurToView(view: View, radius: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setRenderEffect(
                if (radius > 0.01f)
                    RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL)
                else null
            )
        } else {
            view.alpha = if (radius > 0.01f) 0f else 1f
        }
    }

    // ----------------------------------------------------------------------------------
    // Glance bar toggles
    // ----------------------------------------------------------------------------------

    private fun initGlance() {
        binding.glanceBatteryRow.setOnClickListener {
            prefs.glanceShowBattery = !prefs.glanceShowBattery
            populateGlance()
        }
        binding.glanceSpendRow.setOnClickListener {
            prefs.glanceShowSpend = !prefs.glanceShowSpend
            populateGlance()
        }
        binding.glanceAlarmRow.setOnClickListener {
            prefs.glanceShowAlarm = !prefs.glanceShowAlarm
            populateGlance()
        }
        binding.glanceStepsRow.setOnClickListener { onStepsToggleClicked() }
        populateGlance()
    }

    private fun populateGlance() {
        binding.glanceBatteryToggle.text = getString(if (prefs.glanceShowBattery) R.string.on else R.string.off)
        binding.glanceSpendToggle.text = getString(if (prefs.glanceShowSpend) R.string.on else R.string.off)
        binding.glanceAlarmToggle.text = getString(if (prefs.glanceShowAlarm) R.string.on else R.string.off)
        binding.glanceStepsToggle.text = getString(if (prefs.glanceShowSteps) R.string.on else R.string.off)
    }

    private fun onStepsToggleClicked() {
        if (prefs.glanceShowSteps) {
            prefs.glanceShowSteps = false
            populateGlance()
            return
        }
        val ctx = requireContext()
        if (!HealthSteps.isAvailable(ctx)) {
            ctx.showToast("Install Health Connect to enable steps")
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            if (HealthSteps.hasPermission(ctx)) {
                prefs.glanceShowSteps = true
                populateGlance()
            } else {
                runCatching { healthPermissionLauncher.launch(HealthSteps.READ_STEPS_PERMISSION) }
                    .onFailure { ctx.showToast("Could not request Health Connect permission") }
            }
        }
    }

    private fun animatePrivacy(enabled: Boolean) {
        refreshPrivacyViews()
        val target = if (enabled) PRIVACY_BLUR_RADIUS else 0f
        privacyAnimator?.cancel()
        privacyAnimator = ValueAnimator.ofFloat(currentBlurRadius, target).apply {
            duration = 320L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                val r = it.animatedValue as Float
                currentBlurRadius = r
                privacyViews.forEach { v -> applyBlurToView(v, r) }
            }
            start()
        }
    }

}

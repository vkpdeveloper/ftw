package com.vkpdeveloper.ftw

import android.annotation.SuppressLint
import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.findNavController
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.databinding.ActivityMainBinding
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import com.vkpdeveloper.ftw.finance.MoneyLogScheduler
import com.vkpdeveloper.ftw.finance.MonthlySpendReportGenerator
import com.vkpdeveloper.ftw.finance.MonthlySpendReportReceiver
import com.vkpdeveloper.ftw.finance.MonthlySpendReportScheduler
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.finance.PendingMoneyTransaction
import com.vkpdeveloper.ftw.helper.getColorFromAttr
import com.vkpdeveloper.ftw.helper.hasBeenDays
import com.vkpdeveloper.ftw.helper.hasBeenHours
import com.vkpdeveloper.ftw.helper.hasBeenMinutes
import com.vkpdeveloper.ftw.helper.isDarkThemeOn
import com.vkpdeveloper.ftw.helper.isDaySince
import com.vkpdeveloper.ftw.helper.isDefaultLauncher
import com.vkpdeveloper.ftw.helper.isEinkDisplay
import com.vkpdeveloper.ftw.helper.isFtwDefault
import com.vkpdeveloper.ftw.helper.isTablet
import com.vkpdeveloper.ftw.helper.openUrl
import com.vkpdeveloper.ftw.helper.openHomeSettings
import com.vkpdeveloper.ftw.helper.PerfLog
import com.vkpdeveloper.ftw.helper.rateApp
import com.vkpdeveloper.ftw.helper.shareApp
import com.vkpdeveloper.ftw.helper.showToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.os.SystemClock
import java.util.Calendar

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var navController: NavController
    private lateinit var viewModel: MainViewModel
    private lateinit var binding: ActivityMainBinding
    private var timerJob: Job? = null
    private var activePendingMoneyTransaction: PendingMoneyTransaction? = null
    private var selectedMoneyLogCategoryIndex = 0
    private var moneyLogCategories: List<String> = com.vkpdeveloper.ftw.config.AppConfig.DEFAULT_CATEGORIES
    private var startupStartMs: Long = 0L

    /** SAF tree picker for the money-log root folder. Result is null if cancelled. */
    private val pickRootFolder: ActivityResultLauncher<Uri?> =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            handleRootFolderResult(uri)
        }

    /** ROLE_HOME picker (Android 10+). We only care that the activity returned. */
    private val pickHomeRole: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK && !isDefaultLauncher())
                openHomeSettings()
        }

//    override fun onBackPressed() {
//        if (navController.currentDestination?.id != R.id.mainFragment)
//            super.onBackPressed()
//    }

    override fun attachBaseContext(context: Context) {
        val newConfig = Configuration(context.resources.configuration)
        newConfig.fontScale = Prefs(context).textSizeScale
        applyOverrideConfiguration(newConfig)
        super.attachBaseContext(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        startupStartMs = SystemClock.elapsedRealtime()
        prefs = Prefs(this)
        if (isEinkDisplay()) prefs.appTheme = AppCompatDelegate.MODE_NIGHT_NO
        AppCompatDelegate.setDefaultNightMode(prefs.appTheme)
        com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController.init(prefs)
        com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController.init(prefs)
        com.vkpdeveloper.ftw.finance.CurrencyController.init(this, prefs)
        com.vkpdeveloper.ftw.helper.AppAliasController.init(this, prefs)
        com.vkpdeveloper.ftw.backup.BackupController.init(prefs)

        // Backup-restore detection. Android's auto-backup restores our
        // SharedPreferences on a fresh install if the user signs in with
        // the same Google account. That makes a "new install" look like
        // an upgrade and silently skips the welcome flow. We compare
        // firstOpenTime (a backed-up pref the previous install wrote)
        // against PackageInfo.firstInstallTime (native, reset on every
        // install). If the recorded firstOpenTime predates this install
        // by more than a minute, the prefs are from a different/previous
        // install — reset the onboarding state so the user goes through
        // the welcome flow again. None of the previously-granted system
        // permissions (SAF root URI, ROLE_HOME, etc.) survive an uninstall
        // anyway, so the user genuinely needs to redo setup.
        val firstInstallTime = runCatching {
            packageManager.getPackageInfo(packageName, 0).firstInstallTime
        }.getOrDefault(0L)
        val backupRestored = prefs.firstOpenTime > 0L &&
            firstInstallTime > 0L &&
            prefs.firstOpenTime < firstInstallTime - 60_000L
        if (backupRestored) {
            prefs.firstOpen = true
            prefs.firstOpenTime = 0L
            prefs.onboardingDone = false
            prefs.onboardingStep = 0
        }

        // Existing-user migration: anyone whose firstOpen has already
        // flipped to false is treated as having completed onboarding so
        // they don't get bounced into the welcome flow on update.
        if (!prefs.firstOpen && !prefs.onboardingDone) {
            prefs.onboardingDone = true
        }

        // Gate: brand-new users go through OnboardingActivity first. We
        // start it before any UI/init work so the heavy MainActivity setup
        // doesn't run for users who haven't even committed to making FTW
        // their launcher yet.
        if (!prefs.onboardingDone) {
            super.onCreate(savedInstanceState)
            startActivity(
                Intent(this, com.vkpdeveloper.ftw.onboarding.OnboardingActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            )
            finish()
            return
        }

        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PerfLog.log("startup.content_view", SystemClock.elapsedRealtime() - startupStartMs)

        navController = this.findNavController(R.id.nav_host_fragment)
        viewModel = ViewModelProvider(this)[MainViewModel::class.java]

        openSpendSetupIfRequested(intent)

        // Daily-wallpaper feature removed: turn it off for anyone who had it on
        // so the worker doesn't keep repainting wallpapers with no UI to stop it.
        if (prefs.dailyWallpaper) viewModel.cancelWallpaperWorker()

        val onBackPressedCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.moneyLogLayout.visibility == View.VISIBLE) {
                    return
                } else if (navController.currentDestination?.id != R.id.mainFragment) {
                    // then we might want to finish the activity or disable this callback.
                    if (navController.popBackStack()) {
                        // Successfully popped back
                    } else {
                        // if you want other system/activity level handling
                    }
                } else {
                    binding.messageLayout.visibility = View.GONE
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, onBackPressedCallback)

        if (prefs.firstOpen) {
            viewModel.firstOpen(true)
            prefs.firstOpen = false
            prefs.firstOpenTime = System.currentTimeMillis()
            viewModel.setDefaultClockApp()
            viewModel.resetLauncherLiveData.call()
        }

        initClickListeners()
        initObservers(viewModel)
        setupOrientation()
        // Permission requests for SMS, overlay, notification listener, and
        // battery optimisation are no longer fired here. They are now
        // requested just-in-time at money-log entry points and from the
        // Settings → System → Setup hub. See OnboardingActivity for the
        // first-run flow.
        binding.root.post { startDeferredInitialization() }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(FLAG_LAYOUT_NO_LIMITS)
    }

    override fun onStart() {
        super.onStart()
        // Settings runs in its own activity now, so it flags this rather than
        // signalling through a shared view model.
        if (prefs.pendingMessageCheck) {
            prefs.pendingMessageCheck = false
            checkForMessages()
        }
        restartLauncherOrCheckTheme()
        MoneyLogRepository(this).enqueueNightlyReconciliationIfNeeded()
        showPendingMoneyLogIfNeeded()
    }

    override fun onStop() {
        // Intentionally NOT calling backToHomeScreen() here. onStop fires
        // both when the user leaves (home/recents) AND when we launch a
        // child activity for permissions (system settings, ROLE_HOME,
        // SAF, runtime perms). Popping the nav stack in the latter case
        // kicks the user out of fragments like SetupFragment every time
        // they grant a single permission. The home-stack pop is now
        // driven only by onUserLeaveHint (real "user left") and
        // onNewIntent (HOME intent re-delivery).
        super.onStop()
    }

    override fun onDestroy() {
        AppConfigStore.stopMirroring(this)
        com.vkpdeveloper.ftw.config.BudgetStore.stopMirroring(this)
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        // Skip the home-stack pop while a permission grant round trip is
        // in flight (SetupFragment) — otherwise every system-settings
        // grant kicks the user back to the home screen.
        if (!com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard.isActive) backToHomeScreen()
        super.onUserLeaveHint()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (openSpendSetupIfRequested(intent)) return
        // Setting FTW as default launcher redelivers a HOME intent here;
        // same guard keeps SetupFragment on screen.
        if (!com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard.isActive) backToHomeScreen()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppCompatDelegate.setDefaultNightMode(prefs.appTheme)
    }

    private fun initClickListeners() {
        binding.ivClose.setOnClickListener {
            binding.messageLayout.visibility = View.GONE
        }
        binding.moneyLogCategory.setOnClickListener {
            showMoneyLogCategoryPicker()
        }
        binding.moneyLogAction.setOnClickListener {
            saveActiveMoneyLog()
        }
    }

    private fun startDeferredInitialization() {
        val deferredInitStart = SystemClock.elapsedRealtime()
        viewModel.getAppList()
        viewModel.setExchangeRatesWorker()
        viewModel.setSpentsSyncWorker()
        viewModel.setBackupWorker()
        MoneyLogScheduler.scheduleNightlyReconciliation(this)
        MonthlySpendReportScheduler.schedule(this)
        // Habits no longer run 21-day cycles, so there is no nightly rollover to
        // materialise grace days or resets — cancel the periodic work older
        // installs enqueued.
        androidx.work.WorkManager.getInstance(this).cancelUniqueWork("habits-rollover")
        lifecycleScope.launch {
            val configChanged = if (AppConfigStore.configFileExists(this@MainActivity)) {
                AppConfigStore.refreshIfChanged(this@MainActivity) != null
            } else {
                AppConfigStore.ensureExists(this@MainActivity)
                false
            }
            AppConfigStore.startMirroring(this@MainActivity)
            com.vkpdeveloper.ftw.config.BudgetStore.startMirroring(this@MainActivity)
            withContext(Dispatchers.IO) {
                com.vkpdeveloper.ftw.habits.HabitsRegistry.reload(this@MainActivity)
                // Pull each habit's startDate onto the day it was first marked
                // done. Habits created long before the user got to them would
                // otherwise count the intervening weeks as elapsed-but-missed.
                runCatching {
                    com.vkpdeveloper.ftw.habits.HabitsRepository(this@MainActivity).alignStartDates()
                }
                com.vkpdeveloper.ftw.habits.HabitReminderScheduler.scheduleAll(this@MainActivity)
            }
            if (configChanged) viewModel.refreshHome(true)
            moneyLogCategories = AppConfigStore.loadCategories(this@MainActivity)
            val budgetChanged = com.vkpdeveloper.ftw.config.BudgetStore.refreshIfChanged(this@MainActivity)
            if (!budgetChanged) com.vkpdeveloper.ftw.config.BudgetStore.ensureExists(this@MainActivity)
            withContext(Dispatchers.IO) {
                MonthlySpendReportGenerator(this@MainActivity).generateIfDue()
            }?.let {
                MonthlySpendReportReceiver.showReportNotification(this@MainActivity, it)
            }
            PerfLog.log("startup.deferred_init", SystemClock.elapsedRealtime() - deferredInitStart)
        }
    }

    private fun initObservers(viewModel: MainViewModel) {
        viewModel.launcherResetFailed.observe(this) {
            openLauncherChooser(it)
        }
        viewModel.resetLauncherLiveData.observe(this) {
            if (isDefaultLauncher()) openHomeSettings()
            else launchHomeRolePicker()
        }
        viewModel.checkForMessages.observe(this) {
            checkForMessages()
        }

        // viewModel.showDialog.observe(this) {
        //     when (it) {
                // Constants.Dialog.ABOUT -> {
                //     showMessageDialog(R.string.app_name, R.string.welcome_to_olauncher_settings, R.string.okay) {
                //         binding.messageLayout.visibility = View.GONE
                //     }
                // }

                // Constants.Dialog.REVIEW -> {
                //     prefs.userState = Constants.UserState.RATE
                //     showMessageDialog(R.string.hey, R.string.review_message, R.string.leave_a_review) {
                //         prefs.rateClicked = true
                //         showToast("😇❤️")
                //         rateApp()
                //     }
                // }

                // Constants.Dialog.RATE -> {
                //     prefs.userState = Constants.UserState.SHARE
                //     showMessageDialog(R.string.app_name, R.string.rate_us_message, R.string.rate_now) {
                //         prefs.rateClicked = true
                //         showToast("🤩❤️")
                //         rateApp()
                //     }
                // }
                //
                // Constants.Dialog.SHARE -> {
                //     prefs.shareShownTime = System.currentTimeMillis()
                //     showMessageDialog(R.string.hey, R.string.share_message, R.string.share_now) {
                //         showToast("😊❤️")
                //         shareApp()
                //     }
                // }
                //
                // Constants.Dialog.HIDDEN -> {
                //     showMessageDialog(R.string.hidden_apps, R.string.hidden_apps_message, R.string.okay) {
                //     }
                // }
                //
                // Constants.Dialog.KEYBOARD -> {
                //     showMessageDialog(R.string.app_name, R.string.keyboard_message, R.string.okay) {
                //     }
                // }
                //
                // Constants.Dialog.DIGITAL_WELLBEING -> {
                //     showMessageDialog(R.string.screen_time, R.string.app_usage_message, R.string.permission) {
                //         startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                //     }
                // }
                //
                // Constants.Dialog.PRO_MESSAGE -> {
                //     showMessageDialog(R.string.hey, R.string.pro_message, R.string.olauncher_pro) {
                //         openUrl(Constants.URL_OLAUNCHER_PRO)
                //     }
                // }
            // }
        // }
    }

    private fun showMessageDialog(title: Int, message: Int, action: Int, clickListener: () -> Unit) {
        binding.tvTitle.text = getString(title)
        binding.tvMessage.text = getString(message)
        binding.tvAction.text = getString(action)
        binding.tvAction.setOnClickListener {
            clickListener()
            binding.messageLayout.visibility = View.GONE
        }
        binding.messageLayout.visibility = View.VISIBLE
    }

    private fun checkForMessages() {
        if (prefs.firstOpenTime == 0L)
            prefs.firstOpenTime = System.currentTimeMillis()

        val calendar = Calendar.getInstance()
        val dayOfYear = calendar.get(Calendar.DAY_OF_YEAR)
        if (dayOfYear == 1 && dayOfYear != prefs.shownOnDayOfYear) {
            prefs.shownOnDayOfYear = dayOfYear
            showMessageDialog(R.string.hey, R.string.new_year_wish, R.string.cheers) {}
            return
        } else if (dayOfYear == 32 && dayOfYear != prefs.shownOnDayOfYear) {
            prefs.shownOnDayOfYear = dayOfYear
            showMessageDialog(R.string.hey, R.string.new_year_wish_1, R.string.cheers) {}
            return
        }

        when (prefs.userState) {
            Constants.UserState.START -> {
                if (prefs.firstOpenTime.hasBeenMinutes(10))
                    prefs.userState = Constants.UserState.REVIEW
            }

            // Daily-wallpaper feature removed; users parked in this state move on.
            Constants.UserState.WALLPAPER -> prefs.userState = Constants.UserState.REVIEW

            Constants.UserState.REVIEW -> {
                if (prefs.rateClicked)
                    prefs.userState = Constants.UserState.SHARE
                else if (isFtwDefault(this) && prefs.firstOpenTime.hasBeenHours(1))
                    viewModel.showDialog.postValue(Constants.Dialog.REVIEW)
            }

            Constants.UserState.RATE -> {
                if (prefs.rateClicked)
                    prefs.userState = Constants.UserState.SHARE
                else if (isFtwDefault(this)
                    && prefs.firstOpenTime.isDaySince() >= 7
                    && calendar.get(Calendar.HOUR_OF_DAY) >= 16
                ) viewModel.showDialog.postValue(Constants.Dialog.RATE)
            }

            Constants.UserState.SHARE -> {
                if (isFtwDefault(this) && prefs.firstOpenTime.hasBeenDays(14)
                    && prefs.shareShownTime.isDaySince() >= 70
                    && calendar.get(Calendar.HOUR_OF_DAY) >= 16
                ) viewModel.showDialog.postValue(Constants.Dialog.SHARE)
            }
        }
    }

    @SuppressLint("SourceLockedOrientationActivity")
    private fun setupOrientation() {
        if (isTablet(this) || Build.VERSION.SDK_INT == Build.VERSION_CODES.O)
            return
        // In Android 8.0, windowIsTranslucent cannot be used with screenOrientation=portrait
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    private fun backToHomeScreen() {
        binding.messageLayout.visibility = View.GONE
        if (binding.moneyLogLayout.visibility != View.VISIBLE && navController.currentDestination?.id != R.id.mainFragment)
            navController.popBackStack(R.id.mainFragment, false)
    }

    private fun openSpendSetupIfRequested(sourceIntent: Intent): Boolean {
        if (!sourceIntent.getBooleanExtra(EXTRA_OPEN_SPEND_SETUP, false)) return false
        sourceIntent.removeExtra(EXTRA_OPEN_SPEND_SETUP)
        binding.root.post {
            runCatching {
                if (navController.currentDestination?.id != R.id.setupFragment) {
                    navController.popBackStack(R.id.mainFragment, false)
                    navController.navigate(
                        R.id.setupFragment,
                        androidx.core.os.bundleOf(
                            com.vkpdeveloper.ftw.ui.SetupFragment.ARG_MODE to
                                com.vkpdeveloper.ftw.ui.SetupFragment.MODE_SPEND,
                        ),
                    )
                }
            }.onFailure {
                com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard.end()
            }
        }
        return true
    }

    private fun openLauncherChooser(resetFailed: Boolean) {
        if (resetFailed) {
            val intent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
            startActivity(intent)
        }
    }

    private fun restartLauncherOrCheckTheme(forceRestart: Boolean = false) {
        if (forceRestart) {
            recreate()
        } else
            checkTheme()
    }

    private fun showPendingMoneyLogIfNeeded() {
        if (binding.moneyLogLayout.visibility == View.VISIBLE) return
        val pending = MoneyLogRepository(this).firstPending() ?: return
        if (prefs.moneyLogDirectoryUri.isNotBlank() && canShowMoneyLogOverlay()) {
            startService(Intent(this, com.vkpdeveloper.ftw.finance.MoneyLogOverlayService::class.java))
            return
        }
        if (prefs.moneyLogDirectoryUri.isBlank()) {
            showMoneyLogDirectoryRequiredDialog()
        } else {
            showMoneyLogDialog(pending)
        }
    }

    private fun canShowMoneyLogOverlay(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)

    private fun showMoneyLogDirectoryRequiredDialog() {
        activePendingMoneyTransaction = null
        binding.moneyLogTitle.text = "Money log folder"
        binding.moneyLogDetected.text =
            "Select a folder once. FTW will create a finance folder inside it and save weekly JSON files there."
        binding.moneyLogAmountLabel.visibility = View.GONE
        binding.moneyLogAmount.visibility = View.GONE
        binding.moneyLogCategoryLabel.visibility = View.GONE
        binding.moneyLogCategory.visibility = View.GONE
        binding.moneyLogAccountLabel.visibility = View.GONE
        binding.moneyLogAccount.visibility = View.GONE
        binding.moneyLogRemarkLabel.visibility = View.GONE
        binding.moneyLogRemark.visibility = View.GONE
        binding.moneyLogAction.text = "Select"
        binding.moneyLogLayout.visibility = View.VISIBLE
    }

    private fun showMoneyLogDialog(pending: PendingMoneyTransaction) {
        activePendingMoneyTransaction = pending
        selectedMoneyLogCategoryIndex = categoryIndexFor(pending)
        val isReconciliation = pending.source == "reconciliation"
        binding.moneyLogTitle.text = if (isReconciliation) "Day-end check" else "Log spend"
        binding.moneyLogDetected.text = listOfNotNull(
            if (isReconciliation) "Enter a missing spend, or save 0 if nothing is missing." else "${com.vkpdeveloper.ftw.finance.CurrencyController.resolve(prefs).symbol}${pending.detectedAmount}",
            pending.bankName.takeIf { it.isNotBlank() },
            pending.accountLast4.takeIf { it.isNotBlank() }?.let { "A/C $it" },
            pending.merchant.takeIf { it.isNotBlank() }
        ).joinToString("  ")
        binding.moneyLogAmountLabel.visibility = View.VISIBLE
        binding.moneyLogAmount.visibility = View.VISIBLE
        binding.moneyLogCategoryLabel.visibility = View.VISIBLE
        binding.moneyLogCategory.visibility = View.VISIBLE
        binding.moneyLogAccountLabel.visibility = View.VISIBLE
        binding.moneyLogAccount.visibility = View.VISIBLE
        binding.moneyLogRemarkLabel.visibility = View.VISIBLE
        binding.moneyLogRemark.visibility = View.VISIBLE
        binding.moneyLogAmount.setText(pending.amount.toString())
        binding.moneyLogCategory.text = moneyLogCategories[selectedMoneyLogCategoryIndex]
        binding.moneyLogAccount.setText(pending.accountId)
        binding.moneyLogRemark.setText("")
        binding.moneyLogAction.text = "Save"
        binding.moneyLogLayout.visibility = View.VISIBLE
    }

    private fun saveActiveMoneyLog() {
        val pending = activePendingMoneyTransaction
        if (pending == null) {
            openMoneyLogDirectoryPicker()
            return
        }

        val amount = binding.moneyLogAmount.text.toString().trim().toDoubleOrNull()
        val accountId = binding.moneyLogAccount.text.toString().trim()
        if (amount == null || (amount <= 0.0 && pending.source != "reconciliation")) {
            showToast("Confirm the amount")
            return
        }
        if (accountId.isBlank()) {
            showToast("Select the bank account")
            return
        }

        val result = MoneyLogRepository(this).finalizePending(
            pending = pending,
            amount = amount,
            category = binding.moneyLogCategory.text.toString(),
            accountId = accountId,
            remark = binding.moneyLogRemark.text.toString().trim(),
        )
        result.onSuccess {
            binding.moneyLogLayout.visibility = View.GONE
            activePendingMoneyTransaction = null
            showPendingMoneyLogIfNeeded()
        }.onFailure {
            showToast(it.message ?: "Could not save money log")
        }
    }

    private fun categoryIndexFor(pending: PendingMoneyTransaction): Int {
        val merchant = pending.merchant.trim()
        val index = moneyLogCategories.indexOfFirst { it.equals(merchant, ignoreCase = true) }
        return if (index >= 0) index else 0
    }

    private fun showMoneyLogCategoryPicker() {
        if (moneyLogCategories.isEmpty()) return
        val items = moneyLogCategories.toTypedArray()
        val current = selectedMoneyLogCategoryIndex.coerceIn(0, items.size - 1)
        AlertDialog.Builder(this)
            .setTitle("Category")
            .setSingleChoiceItems(items, current) { dialog, which ->
                selectedMoneyLogCategoryIndex = which
                binding.moneyLogCategory.text = moneyLogCategories[which]
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openMoneyLogDirectoryPicker() {
        // null hint = let the user choose any tree. SAF flags are
        // attached automatically by the OpenDocumentTree contract.
        try {
            pickRootFolder.launch(null)
        } catch (e: Exception) {
            showToast("Could not open folder picker: ${e.message}")
        }
    }

    private fun launchHomeRolePicker() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(Context.ROLE_SERVICE) as? RoleManager
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                try {
                    pickHomeRole.launch(rm.createRequestRoleIntent(RoleManager.ROLE_HOME))
                    return
                } catch (_: Exception) {
                    // fall through to settings
                }
            }
        }
        openHomeSettings()
    }

    private fun handleRootFolderResult(uri: Uri?) {
        if (uri == null) return  // user cancelled
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            prefs.moneyLogDirectoryUri = ""
            showToast("Permission denied for that folder")
            return
        }
        MoneyLogRepository(this).ensureFinanceDirectory(uri)
            .onSuccess {
                prefs.moneyLogDirectoryUri = uri.toString()
                binding.moneyLogLayout.visibility = View.GONE
                activePendingMoneyTransaction = null
                showPendingMoneyLogIfNeeded()
            }
            .onFailure {
                prefs.moneyLogDirectoryUri = ""
                showToast(it.message ?: "Could not create finance folder")
                showPendingMoneyLogIfNeeded()
            }
    }

    private fun checkTheme() {
        timerJob?.cancel()
        timerJob = lifecycleScope.launch {
            delay(200)
            if ((prefs.appTheme == AppCompatDelegate.MODE_NIGHT_YES && getColorFromAttr(R.attr.primaryColor) != getColor(R.color.white))
                || (prefs.appTheme == AppCompatDelegate.MODE_NIGHT_NO && getColorFromAttr(R.attr.primaryColor) != getColor(R.color.black))
            )
                restartLauncherOrCheckTheme(true)
        }
    }

    companion object {
        /** Set by OnboardingActivity when the user opts into the spending-tracker setup. */
        const val EXTRA_OPEN_SPEND_SETUP = "extra_open_spend_setup"
    }
}

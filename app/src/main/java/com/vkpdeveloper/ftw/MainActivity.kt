package com.vkpdeveloper.ftw

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.findNavController
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.databinding.ActivityMainBinding
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import com.vkpdeveloper.ftw.finance.MoneyLogScheduler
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
import com.vkpdeveloper.ftw.helper.rateApp
import com.vkpdeveloper.ftw.helper.requestHomeRole
import com.vkpdeveloper.ftw.helper.setPlainWallpaper
import com.vkpdeveloper.ftw.helper.shareApp
import com.vkpdeveloper.ftw.helper.showToast
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
        prefs = Prefs(this)
        if (isEinkDisplay()) prefs.appTheme = AppCompatDelegate.MODE_NIGHT_NO
        AppCompatDelegate.setDefaultNightMode(prefs.appTheme)
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        navController = this.findNavController(R.id.nav_host_fragment)
        viewModel = ViewModelProvider(this)[MainViewModel::class.java]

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
        viewModel.getAppList()
        viewModel.setExchangeRatesWorker()
        viewModel.setSpentsSyncWorker()
        setupOrientation()
        requestMoneyLogSmsPermission()
        requestMoneyLogOverlayPermission()
        requestMoneyLogNotificationAccess()
        requestIgnoreBatteryOptimizations()
        MoneyLogScheduler.scheduleNightlyReconciliation(this)

        AppConfigStore.startMirroring(this)
        com.vkpdeveloper.ftw.config.BudgetStore.startMirroring(this)
        lifecycleScope.launch {
            AppConfigStore.ensureExists(this@MainActivity)
            moneyLogCategories = AppConfigStore.loadCategories(this@MainActivity)
            // Pull budget from disk if available; otherwise create file
            // from current prefs so future installs can recover.
            val pulled = com.vkpdeveloper.ftw.config.BudgetStore.refresh(this@MainActivity)
            if (!pulled) com.vkpdeveloper.ftw.config.BudgetStore.ensureExists(this@MainActivity)
        }

        window.addFlags(FLAG_LAYOUT_NO_LIMITS)
    }

    override fun onStart() {
        super.onStart()
        restartLauncherOrCheckTheme()
        MoneyLogRepository(this).enqueueNightlyReconciliationIfNeeded()
        showPendingMoneyLogIfNeeded()
    }

    override fun onStop() {
        backToHomeScreen()
        super.onStop()
    }

    override fun onDestroy() {
        AppConfigStore.stopMirroring(this)
        com.vkpdeveloper.ftw.config.BudgetStore.stopMirroring(this)
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        backToHomeScreen()
        super.onUserLeaveHint()
    }

    override fun onNewIntent(intent: Intent?) {
        backToHomeScreen()
        super.onNewIntent(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppCompatDelegate.setDefaultNightMode(prefs.appTheme)
        if (prefs.dailyWallpaper && AppCompatDelegate.getDefaultNightMode() == AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM) {
            setPlainWallpaper()
            viewModel.setWallpaperWorker()
            recreate()
        }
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

    private fun initObservers(viewModel: MainViewModel) {
        viewModel.launcherResetFailed.observe(this) {
            openLauncherChooser(it)
        }
        viewModel.resetLauncherLiveData.observe(this) {
            if (isDefaultLauncher()) openHomeSettings()
            else requestHomeRole(Constants.REQUEST_CODE_LAUNCHER_SELECTOR)
        }
        viewModel.checkForMessages.observe(this) {
            checkForMessages()
        }
        viewModel.showDialog.observe(this) {
            when (it) {
                Constants.Dialog.ABOUT -> {
                    showMessageDialog(R.string.app_name, R.string.welcome_to_olauncher_settings, R.string.okay) {
                        binding.messageLayout.visibility = View.GONE
                    }
                }

                Constants.Dialog.WALLPAPER -> {
                    prefs.wallpaperMsgShown = true
                    prefs.userState = Constants.UserState.REVIEW
                    showMessageDialog(R.string.did_you_know, R.string.wallpaper_message, R.string.enable) {
                        prefs.dailyWallpaper = true
                        viewModel.setWallpaperWorker()
                        showToast(getString(R.string.your_wallpaper_will_update_shortly))
                    }
                }

                Constants.Dialog.REVIEW -> {
                    prefs.userState = Constants.UserState.RATE
                    showMessageDialog(R.string.hey, R.string.review_message, R.string.leave_a_review) {
                        prefs.rateClicked = true
                        showToast("😇❤️")
                        rateApp()
                    }
                }

                Constants.Dialog.RATE -> {
                    prefs.userState = Constants.UserState.SHARE
                    showMessageDialog(R.string.app_name, R.string.rate_us_message, R.string.rate_now) {
                        prefs.rateClicked = true
                        showToast("🤩❤️")
                        rateApp()
                    }
                }

                Constants.Dialog.SHARE -> {
                    prefs.shareShownTime = System.currentTimeMillis()
                    showMessageDialog(R.string.hey, R.string.share_message, R.string.share_now) {
                        showToast("😊❤️")
                        shareApp()
                    }
                }

                Constants.Dialog.HIDDEN -> {
                    showMessageDialog(R.string.hidden_apps, R.string.hidden_apps_message, R.string.okay) {
                    }
                }

                Constants.Dialog.KEYBOARD -> {
                    showMessageDialog(R.string.app_name, R.string.keyboard_message, R.string.okay) {
                    }
                }

                Constants.Dialog.DIGITAL_WELLBEING -> {
                    showMessageDialog(R.string.screen_time, R.string.app_usage_message, R.string.permission) {
                        startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    }
                }

                Constants.Dialog.PRO_MESSAGE -> {
                    showMessageDialog(R.string.hey, R.string.pro_message, R.string.olauncher_pro) {
                        openUrl(Constants.URL_OLAUNCHER_PRO)
                    }
                }
            }
        }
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
                    prefs.userState = Constants.UserState.WALLPAPER
            }

            Constants.UserState.WALLPAPER -> {
                if (prefs.wallpaperMsgShown || prefs.dailyWallpaper)
                    prefs.userState = Constants.UserState.REVIEW
                else if (isFtwDefault(this))
                    viewModel.showDialog.postValue(Constants.Dialog.WALLPAPER)
            }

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

    private fun setPlainWallpaper() {
        if (this.isDarkThemeOn())
            setPlainWallpaper(this, android.R.color.black)
        else setPlainWallpaper(this, android.R.color.white)
    }

    private fun openLauncherChooser(resetFailed: Boolean) {
        if (resetFailed) {
            val intent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
            startActivity(intent)
        }
    }

    private fun restartLauncherOrCheckTheme(forceRestart: Boolean = false) {
        if (forceRestart || prefs.launcherRestartTimestamp.hasBeenHours(4)) {
            prefs.launcherRestartTimestamp = System.currentTimeMillis()
            cacheDir.deleteRecursively()
            recreate()
        } else
            checkTheme()
    }

    private fun requestMoneyLogSmsPermission() {
        val permissions = listOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
            .filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            .toTypedArray()
        if (permissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, permissions, 904)
        }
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

    private fun requestMoneyLogOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }
    }

    private fun requestMoneyLogNotificationAccess() {
        val enabledListeners = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
        if (enabledListeners?.contains(packageName, ignoreCase = true) != true) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            e.printStackTrace()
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
            if (isReconciliation) "Enter a missing spend, or save 0 if nothing is missing." else "INR ${pending.detectedAmount}",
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
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        startActivityForResult(intent, Constants.REQUEST_CODE_MONEY_LOG_DIRECTORY)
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

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            Constants.REQUEST_CODE_MONEY_LOG_DIRECTORY -> {
                val uri: Uri? = data?.data
                if (resultCode == Activity.RESULT_OK && uri != null) {
                    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    contentResolver.takePersistableUriPermission(uri, flags)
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
            }

            Constants.REQUEST_CODE_ENABLE_ADMIN -> {
                if (resultCode == Activity.RESULT_OK)
                    prefs.lockModeOn = true
            }

            Constants.REQUEST_CODE_LAUNCHER_SELECTOR -> {
                if (resultCode != Activity.RESULT_OK && !isDefaultLauncher())
                    openHomeSettings()
            }
        }
    }
}

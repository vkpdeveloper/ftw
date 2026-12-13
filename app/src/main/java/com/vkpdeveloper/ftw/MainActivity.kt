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
import android.view.WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER
import com.vkpdeveloper.ftw.ui.compose.glass.followGlassBlur
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import androidx.compose.runtime.snapshotFlow
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupCard
import com.vkpdeveloper.ftw.ui.compose.dialogs.SpendQueue
import com.vkpdeveloper.ftw.ui.compose.dialogs.leaveFirstSpendForLater
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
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
import com.vkpdeveloper.ftw.storage.CustomRootAdopter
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
    /** In-app spend pop-up, used when FTW can't draw over other apps. */
    private var spendPopupOpen by mutableStateOf(false)
    private var popupMessage by mutableStateOf<PopupMessage?>(null)

    private data class PopupMessage(val title: String, val message: String, val action: String, val onAction: () -> Unit)
    private var startupStartMs: Long = 0L

    /** SAF tree picker for the money-log root folder. Result is null if cancelled. */
    private val pickRootFolder: ActivityResultLauncher<Uri?> =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            handleRootFolderResult(uri)
        }

    /**
     * ROLE_HOME picker (Android 10+). A cancel the user chose is respected;
     * an instant one means the system won't show the dialog any more (denied
     * too often), so fall back to the default-apps screen.
     */
    private var homeRoleAskedAt = 0L
    private val pickHomeRole: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val instant = SystemClock.elapsedRealtime() - homeRoleAskedAt < 1_000L
            if (result.resultCode != Activity.RESULT_OK && instant && !isDefaultLauncher())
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
        com.vkpdeveloper.ftw.ui.compose.theme.FtwStyleController.init(prefs)
        com.vkpdeveloper.ftw.finance.CurrencyController.init(this, prefs)
        com.vkpdeveloper.ftw.helper.AppAliasController.init(this, prefs)
        com.vkpdeveloper.ftw.backup.BackupController.init(prefs)

        // Backup-restore detection. Android's auto-backup restores our
        // SharedPreferences on a fresh install if the user signs in with
        // the same Google account. That makes a "new install" look like
        // an upgrade and silently skips the home tour. We compare
        // firstOpenTime (a backed-up pref the previous install wrote)
        // against PackageInfo.firstInstallTime (native, reset on every
        // install). If the recorded firstOpenTime predates this install
        // by more than a minute, the prefs are from a different/previous
        // install — treat it as a first open so the home tour runs again.
        // None of the previously-granted system
        // permissions (SAF root URI, ROLE_HOME, etc.) survive an uninstall
        // anyway, so the user genuinely needs to redo setup.
        // Only the first launch of an install can see restored prefs. The
        // marker sits outside every backup, so later launches skip the
        // package lookup.
        val installChecked = java.io.File(noBackupFilesDir, "install_checked")
        if (!installChecked.exists()) {
            val firstInstallTime = runCatching {
                packageManager.getPackageInfo(packageName, 0).firstInstallTime
            }.getOrDefault(0L)
            val backupRestored = prefs.firstOpenTime > 0L &&
                firstInstallTime > 0L &&
                prefs.firstOpenTime < firstInstallTime - 60_000L
            if (backupRestored) {
                prefs.firstOpen = true
                prefs.firstOpenTime = 0L
            }
            runCatching { installChecked.createNewFile() }
        }

        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PerfLog.log("startup.content_view", SystemClock.elapsedRealtime() - startupStartMs)

        navController = this.findNavController(R.id.nav_host_fragment)
        viewModel = ViewModelProvider(this)[MainViewModel::class.java]

        // Daily-wallpaper feature removed: turn it off for anyone who had it on
        // so the worker doesn't keep repainting wallpapers with no UI to stop it.
        if (prefs.dailyWallpaper) viewModel.cancelWallpaperWorker()

        val onBackPressedCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (navController.currentDestination?.id != R.id.mainFragment) {
                    // then we might want to finish the activity or disable this callback.
                    if (navController.popBackStack()) {
                        // Successfully popped back
                    } else {
                        // if you want other system/activity level handling
                    }
                }
            }
        }
        // No lifecycle owner on purpose: an owned callback is re-added on every
        // ON_START, after the fragments', which puts this catch-all above every
        // Compose BackHandler and swallows back after the app returns from the
        // background. Added once here, it stays the lowest-priority fallback.
        onBackPressedDispatcher.addCallback(onBackPressedCallback)

        if (prefs.firstOpen) {
            viewModel.firstOpen(true)
            prefs.firstOpen = false
            prefs.firstOpenTime = System.currentTimeMillis()
            viewModel.setDefaultClockApp()
            // Tips start off on a new install. A choice already saved (a restore) stays.
            if (!prefs.hasTipsChoice) prefs.tipsEnabled = false
            // No welcome screen: home opens with the tour, which asks for the
            // home role in its second step.
            prefs.homeTourStep = com.vkpdeveloper.ftw.ui.compose.screens.home.TourStep.HOME.name
        }

        com.vkpdeveloper.ftw.assistant.AssistantHandoff.take(intent)
        // A computer asked for one of the launcher's pages: home starts on it, or under the app list.
        val page = if (savedInstanceState == null) takeLauncherPage(intent) else null
        page?.homeView?.let { name ->
            com.vkpdeveloper.ftw.assistant.DockHandoff.pendingHomeView =
                com.vkpdeveloper.ftw.ui.compose.screens.home.HomeView.entries.firstOrNull { it.name == name }
        }
        // After the nav host has made its graph.
        binding.root.post {
            openAssistantChat(intent)
            page?.let { openDrawer(it) }
        }
        initClickListeners()
        initObservers(viewModel)
        setupOrientation()
        // Permission requests for SMS, overlay, notification listener, and
        // battery optimisation are no longer fired here. They are now
        // requested just-in-time at money-log entry points and from the
        // Settings → System → Setup hub.
        binding.root.post { startDeferredInitialization() }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(FLAG_LAYOUT_NO_LIMITS)
        followStyleWithWallpaper()
    }

    /**
     * Glass shows the phone's wallpaper behind the launcher; Paper keeps the
     * theme's solid window with the wallpaper hidden. Follows the live style,
     * so switching needs no restart.
     */
    private fun followStyleWithWallpaper() {
        // Paper's solid background makes the window surface opaque. A surface
        // keeps that once created, so a later switch to Glass would never be
        // cleared between frames (old pages ghost through) and never show the
        // wallpaper. Paper still paints its solid background, so it looks the same.
        window.setFormat(PixelFormat.TRANSLUCENT)
        // Glass: blur the wallpaper behind open pages and sheets where the phone can.
        followGlassBlur()
        val paperBackground = window.decorView.background
        lifecycleScope.launch {
            snapshotFlow { com.vkpdeveloper.ftw.ui.compose.theme.FtwStyleController.selected }.collect { style ->
                if (style == com.vkpdeveloper.ftw.ui.compose.theme.FtwStyle.GLASS) {
                    com.vkpdeveloper.ftw.ui.compose.glass.WallpaperTint.start(this@MainActivity)
                    window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
                    window.addFlags(FLAG_SHOW_WALLPAPER)
                } else {
                    window.clearFlags(FLAG_SHOW_WALLPAPER)
                    window.setBackgroundDrawable(paperBackground)
                }
            }
        }
    }

    // The Widgets page's bind prompt and configure screens answer here: the
    // configure screen can only be started through AppWidgetHost, which
    // reports back with a request code, not an ActivityResult callback.
    @Deprecated("Needed for AppWidgetHost.startAppWidgetConfigureActivityForResult")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (com.vkpdeveloper.ftw.widgets.WidgetsLab.onActivityResult(this, requestCode, resultCode)) return
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onStart() {
        super.onStart()
        restartLauncherOrCheckTheme()
        MoneyLogRepository(this).enqueueNightlyReconciliationIfNeeded()
        com.vkpdeveloper.ftw.analytics.Analytics.appOpened(this)
    }

    override fun onResume() {
        super.onResume()
        // On resume, not start: a see-through sheet on top (Capture) only pauses home.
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
        // Mirroring stays on: its listener lives on the application context.
        // A recreated activity starts before the old one is destroyed, so
        // stopping here removed the only listener and settings stopped
        // reaching config.json until FTW restarted.
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        // Only search snaps back to home when the user leaves. Settings and
        // chat keep their place: this also fires for the system screens they
        // open (account picker, permission grants, browser sign-in), and
        // pressing home still returns home through onNewIntent. A grant asked
        // for from a chat inside search keeps search open too.
        if (navController.currentDestination?.id == R.id.appListFragment &&
            !com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard.isActive
        ) backToHomeScreen()
        super.onUserLeaveHint()
    }

    override fun onNewIntent(intent: Intent) {
        // Set before the listeners run: a live home clears it, otherwise home reads it when it comes back.
        val goHome = !com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard.isActive
        // A computer asked for one of the launcher's pages (LinkLauncher); never during a permission flow.
        val page = takeLauncherPage(intent)?.takeIf { goHome }
        if (goHome) {
            val asked = page?.homeView ?: intent.getStringExtra(com.vkpdeveloper.ftw.assistant.DockHandoff.EXTRA_HOME_VIEW)
            com.vkpdeveloper.ftw.assistant.DockHandoff.pendingHomeView =
                com.vkpdeveloper.ftw.ui.compose.screens.home.HomeView.entries.firstOrNull { it.name == asked }
                    ?: com.vkpdeveloper.ftw.ui.compose.screens.home.HomeView.ESSENTIALS
        }
        super.onNewIntent(intent)
        setIntent(intent)
        // Setting FTW as default launcher redelivers a HOME intent here;
        // same guard keeps SetupFragment on screen.
        if (goHome) backToHomeScreen()
        page?.let { openDrawer(it) }
        com.vkpdeveloper.ftw.assistant.AssistantHandoff.take(intent)
        openAssistantChat(intent)
    }

    /**
     * The launcher page a computer asked for ([LinkLauncher.EXTRA_OPEN]), read
     * once: the extra is taken off, so a recreated activity doesn't open it again.
     */
    private fun takeLauncherPage(intent: Intent?): com.vkpdeveloper.ftw.link.LinkLauncher.Screen? {
        val page = com.vkpdeveloper.ftw.link.LinkLauncher.parse(intent?.getStringExtra(com.vkpdeveloper.ftw.link.LinkLauncher.EXTRA_OPEN))
        intent?.removeExtra(com.vkpdeveloper.ftw.link.LinkLauncher.EXTRA_OPEN)
        return page
    }

    /** The app list from home, with the keyboard up for search or down for all apps; other pages are home's own. */
    private fun openDrawer(page: com.vkpdeveloper.ftw.link.LinkLauncher.Screen) {
        val keyboard = page.keyboard ?: return
        if (navController.currentDestination?.id != R.id.mainFragment) return
        viewModel.getAppList()
        runCatching {
            navController.navigate(
                R.id.action_mainFragment_to_appListFragment,
                androidx.core.os.bundleOf(
                    Constants.Key.FLAG to Constants.FLAG_LAUNCH_APP,
                    Constants.Key.KEYBOARD to keyboard,
                ),
            )
        }
    }

    /** The assistant bar was pulled up: its question and answer open as a chat. */
    private fun openAssistantChat(intent: Intent?) {
        val (question, answer) = com.vkpdeveloper.ftw.assistant.AssistantHandoff.takeChat(intent) ?: return
        ViewModelProvider(this)[com.vkpdeveloper.ftw.chatgpt.ChatGptViewModel::class.java]
            .continueFromAssistant(question, answer)
        com.vkpdeveloper.ftw.chatgpt.ChatGptFragment.open(navController, backToHome = true)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppCompatDelegate.setDefaultNightMode(prefs.appTheme)
    }

    private fun initClickListeners() {
        binding.toastHost.setContent {
            com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme(darkTheme = prefs.appTheme != AppCompatDelegate.MODE_NIGHT_NO) {
                com.vkpdeveloper.ftw.ui.compose.widgets.ToastHost(aboveDock = true)
            }
        }
        binding.popupHost.visibility = View.GONE
    }

    private var popupHostComposed = false

    /** Composed on first use: most launches never show a pop-up. */
    private fun ensurePopupHost() {
        if (popupHostComposed) return
        popupHostComposed = true
        binding.popupHost.setContent {
            com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme(darkTheme = prefs.appTheme != AppCompatDelegate.MODE_NIGHT_NO) {
                LaunchedEffect(spendPopupOpen, popupMessage) {
                    binding.popupHost.visibility = if (spendPopupOpen || popupMessage != null) View.VISIBLE else View.GONE
                }
                val message = popupMessage
                if (spendPopupOpen) {
                    BackHandler { leaveFirstSpendForLater(this@MainActivity) }
                    SpendQueue(onEmpty = { spendPopupOpen = false })
                } else if (message != null) {
                    BackHandler { popupMessage = null }
                    PopupCard(onDismiss = { popupMessage = null }) {
                        FtwText(text = message.title, style = com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme.typography.textMedium)
                        FtwText(
                            text = message.message,
                            style = com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle(),
                            color = com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme.colors.primary.copy(alpha = 0.7f),
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        PopupButtons(ghost = null, solid = message.action) {
                            message.onAction()
                            popupMessage = null
                        }
                    }
                }
            }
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
        // Full build: the periodic update check, and one now if the last was hours ago. Play: nothing.
        com.vkpdeveloper.ftw.update.Updates.onAppStart(this)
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
        ensurePopupHost()
        popupMessage = PopupMessage(getString(title), getString(message), getString(action), clickListener)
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
        popupMessage = null
        if (!spendPopupOpen && navController.currentDestination?.id != R.id.mainFragment)
            navController.popBackStack(R.id.mainFragment, false)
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

    fun showPendingMoneyLogIfNeeded() {
        if (spendPopupOpen || MoneyLogRepository(this).firstPending() == null) return
        if (canShowMoneyLogOverlay()) {
            startService(Intent(this, com.vkpdeveloper.ftw.finance.MoneyLogOverlayService::class.java))
        } else {
            ensurePopupHost()
            spendPopupOpen = true
        }
    }

    private fun canShowMoneyLogOverlay(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)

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
                    homeRoleAskedAt = SystemClock.elapsedRealtime()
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
        when (val outcome = CustomRootAdopter.adopt(this, uri)) {
            is CustomRootAdopter.Outcome.Adopted -> {
                showToast(CustomRootAdopter.summary(outcome))
                CustomRootAdopter.syncStores(this)
            }
            is CustomRootAdopter.Outcome.Failed -> showToast(outcome.message)
        }
        showPendingMoneyLogIfNeeded()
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
}

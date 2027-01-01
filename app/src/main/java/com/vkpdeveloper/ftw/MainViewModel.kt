package com.vkpdeveloper.ftw

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.os.Build
import android.os.UserHandle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.vkpdeveloper.ftw.applock.AppLock
import com.vkpdeveloper.ftw.applock.AppLockActivity
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.MoneyLogScheduler
import com.vkpdeveloper.ftw.finance.MonthlySpendReportScheduler
import com.vkpdeveloper.ftw.finance.spents.SpentsSyncWorker
import com.vkpdeveloper.ftw.helper.SingleLiveEvent
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.ExchangeRatesWorker
import com.vkpdeveloper.ftw.helper.appUsagePermissionGranted
import com.vkpdeveloper.ftw.helper.formattedTimeSpent
import com.vkpdeveloper.ftw.helper.getAppsList
import com.vkpdeveloper.ftw.helper.hasBeenMinutes
import com.vkpdeveloper.ftw.helper.isFtwDefault
import com.vkpdeveloper.ftw.helper.isPackageInstalled
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.helper.usageStats.EventLogWrapper
import com.vkpdeveloper.ftw.pausedapps.PausedAppActivity
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.ranker.SearchPick
import com.vkpdeveloper.ftw.ranker.UsageIds
import com.vkpdeveloper.ftw.ranker.UsageStore
import com.vkpdeveloper.ftw.update.Updates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.TimeUnit


class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext by lazy { application.applicationContext }
    private val prefs = Prefs(appContext)

    val firstOpen = MutableLiveData<Boolean>()
    val refreshHome = MutableLiveData<Long>(0L)
    val toggleDateTime = MutableLiveData<Unit>()
    val appList = MutableLiveData<List<AppModel>?>()
    val isFtwDefault = MutableLiveData<Boolean>()
    val launcherResetFailed = MutableLiveData<Boolean>()
    val homeAppAlignment = MutableLiveData<Int>()
    val screenTimeValue = MutableLiveData<String>()

    val resetLauncherLiveData = SingleLiveEvent<Unit?>()
    val showDeepModeEndDialog = SingleLiveEvent<Unit?>()
    val showDeepModeStartSheet = SingleLiveEvent<Unit?>()

    /**
     * Set by drawer search's "App lock" result. Home switches to Settings,
     * which clears it and asks for the fingerprint before opening the page.
     */
    val openAppLock = MutableStateFlow(false)

    /** Set by one of ftw's own settings in drawer search; Settings opens that page and clears it. */
    val openSettingsPane = MutableStateFlow<com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsPane?>(null)

    // Undo auto-launch: stores query + timestamp so the drawer can restore it
    var autoLaunchUndoQuery: String? = null
    var autoLaunchUndoTimestamp: Long = 0L

    /** [pick] is set when the app was found by searching, so the typed letters are learned too. */
    fun selectedApp(appModel: AppModel, flag: Int, pick: SearchPick? = null) {
        when (flag) {
            Constants.FLAG_LAUNCH_APP -> {
                UsageStore.recordOpen(appContext, UsageIds.app(appModel.appPackage, appModel.user), pick)
                launchApp(appModel.appPackage, appModel.activityClassName, appModel.user)
            }

            Constants.FLAG_SET_HOME_APP_1 -> {
                prefs.appName1 = appModel.appLabel
                prefs.appPackage1 = appModel.appPackage
                prefs.appUser1 = appModel.user.toString()
                prefs.appActivityClassName1 = appModel.activityClassName
                refreshHome(false)
            }

            Constants.FLAG_SET_HOME_APP_2 -> {
                prefs.appName2 = appModel.appLabel
                prefs.appPackage2 = appModel.appPackage
                prefs.appUser2 = appModel.user.toString()
                prefs.appActivityClassName2 = appModel.activityClassName
                refreshHome(false)
            }

            Constants.FLAG_SET_HOME_APP_3 -> {
                prefs.appName3 = appModel.appLabel
                prefs.appPackage3 = appModel.appPackage
                prefs.appUser3 = appModel.user.toString()
                prefs.appActivityClassName3 = appModel.activityClassName
                refreshHome(false)
            }

            Constants.FLAG_SET_HOME_APP_4 -> {
                prefs.appName4 = appModel.appLabel
                prefs.appPackage4 = appModel.appPackage
                prefs.appUser4 = appModel.user.toString()
                prefs.appActivityClassName4 = appModel.activityClassName
                refreshHome(false)
            }

            Constants.FLAG_SET_HOME_APP_5 -> {
                prefs.appName5 = appModel.appLabel
                prefs.appPackage5 = appModel.appPackage
                prefs.appUser5 = appModel.user.toString()
                prefs.appActivityClassName5 = appModel.activityClassName
                refreshHome(false)
            }

            Constants.FLAG_SET_HOME_APP_6 -> {
                prefs.appName6 = appModel.appLabel
                prefs.appPackage6 = appModel.appPackage
                prefs.appUser6 = appModel.user.toString()
                prefs.appActivityClassName6 = appModel.activityClassName
                refreshHome(false)
            }

            Constants.FLAG_SET_HOME_APP_7 -> {
                prefs.appName7 = appModel.appLabel
                prefs.appPackage7 = appModel.appPackage
                prefs.appUser7 = appModel.user.toString()
                prefs.appActivityClassName7 = appModel.activityClassName
                refreshHome(false)
            }

            Constants.FLAG_SET_HOME_APP_8 -> {
                prefs.appName8 = appModel.appLabel
                prefs.appPackage8 = appModel.appPackage
                prefs.appUser8 = appModel.user.toString()
                prefs.appActivityClassName8 = appModel.activityClassName
                refreshHome(false)
            }

            Constants.FLAG_SET_CLOCK_APP -> {
                prefs.clockAppPackage = appModel.appPackage
                prefs.clockAppUser = appModel.user.toString()
                prefs.clockAppClassName = appModel.activityClassName
            }

            Constants.FLAG_SET_CALENDAR_APP -> {
                prefs.calendarAppPackage = appModel.appPackage
                prefs.calendarAppUser = appModel.user.toString()
                prefs.calendarAppClassName = appModel.activityClassName
            }
        }
    }

    fun firstOpen(value: Boolean) {
        firstOpen.postValue(value)
    }

    fun refreshHome(@Suppress("UNUSED_PARAMETER") appCountUpdated: Boolean) {
        refreshHome.value = (refreshHome.value ?: 0L) + 1L
    }

    fun toggleDateTime() {
        toggleDateTime.postValue(Unit)
    }

    private fun launchApp(packageName: String, activityClassName: String?, userHandle: UserHandle): Boolean {
        val label by lazy { appList.value?.firstOrNull { it.appPackage == packageName }?.appLabel }
        if (DeepModeManager.isActive(appContext) && DeepModeManager.isBlockedApp(packageName)) {
            appContext.startActivity(com.vkpdeveloper.ftw.helper.DeepModeBlockedActivity.intent(appContext, label))
            return false
        }
        // Lock first; the lock screen hands over to the paused gate once unlocked.
        if (AppLock.needsUnlock(appContext, packageName)) {
            appContext.startActivity(
                AppLockActivity.intent(appContext, packageName, label, userHandle, activityClassName, openAfter = true),
            )
            return false
        }
        val pausedApps = PausedAppsStore(appContext)
        if (!pausedApps.isAllowed(packageName)) {
            appContext.startActivity(PausedAppActivity.intent(appContext, packageName, label, userHandle))
            return false
        }
        val launcher = appContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps

        val component = if (activityClassName.isNullOrBlank()) {
            // Only look the activity up when we don't already know it: it's an IPC on the tap path.
            val activityInfo = launcher.getActivityList(packageName, userHandle)
            when (activityInfo.size) {
                0 -> {
                    appContext.showToast(appContext.getString(R.string.app_not_found))
                    return false
                }

                1 -> ComponentName(packageName, activityInfo[0].name)
                else -> ComponentName(packageName, activityInfo[activityInfo.size - 1].name)
            }
        } else {
            ComponentName(packageName, activityClassName)
        }

        return try {
            launcher.startMainActivity(component, userHandle, null, null)
            true
        } catch (e: SecurityException) {
            try {
                launcher.startMainActivity(component, android.os.Process.myUserHandle(), null, null)
                true
            } catch (e: Exception) {
                appContext.showToast(appContext.getString(R.string.unable_to_open_app))
                false
            }
        } catch (e: Exception) {
            appContext.showToast(appContext.getString(R.string.unable_to_open_app))
            false
        }
    }

    fun getAppList() {
        viewModelScope.launch {
            appList.value = getAppsList(appContext)
        }
    }

    fun isFtwDefault() {
        isFtwDefault.value = isFtwDefault(appContext)
    }

    /**
     * Daily-wallpaper feature was removed. This survives one release as a
     * migration shim: it cancels the old periodic worker for users who had
     * the feature enabled and clears the related prefs.
     */
    fun cancelWallpaperWorker() {
        WorkManager.getInstance(appContext).cancelUniqueWork(Constants.WALLPAPER_WORKER_NAME)
        prefs.dailyWallpaperUrl = ""
        prefs.dailyWallpaper = false
    }

    fun updateHomeAlignment(gravity: Int) {
        prefs.homeAlignment = gravity
        homeAppAlignment.value = prefs.homeAlignment
    }

    fun getTodaysScreenTime() {
        if (!prefs.screenTimeEnabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !appContext.appUsagePermissionGranted()) return
        if (screenTimeValue.value != null && prefs.screenTimeLastUpdated.hasBeenMinutes(1).not()) return

        viewModelScope.launch {
            val endTime = System.currentTimeMillis()
            val viewTimeSpent = withContext(Dispatchers.Default) {
                val eventLogWrapper = EventLogWrapper(appContext)
                val calendar = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                val startTime = calendar.timeInMillis

                val timeSpent = eventLogWrapper.aggregateSimpleUsageStats(
                    eventLogWrapper.aggregateForegroundStats(
                        eventLogWrapper.getForegroundStatsByTimestamps(startTime, endTime)
                    )
                )
                appContext.formattedTimeSpent(timeSpent)
            }
            screenTimeValue.postValue(viewTimeSpent)
            prefs.screenTimeLastUpdated = endTime
        }
    }

    fun setDefaultClockApp() {
        viewModelScope.launch {
            try {
                Constants.CLOCK_APP_PACKAGES.firstOrNull { appContext.isPackageInstalled(it) }?.let { packageName ->
                    appContext.packageManager.getLaunchIntentForPackage(packageName)?.component?.className?.let {
                        prefs.clockAppPackage = packageName
                        prefs.clockAppClassName = it
                        prefs.clockAppUser = android.os.Process.myUserHandle().toString()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /** Not in viewModelScope: closing the launcher early must not drop jobs that are set up once per process. */
    fun scheduleBackgroundJobs() {
        CoroutineScope(Dispatchers.Default).launch {
            setExchangeRatesWorker()
            setSpentsSyncWorker()
            setBackupWorker()
            MoneyLogScheduler.scheduleNightlyReconciliation(appContext)
            MonthlySpendReportScheduler.schedule(appContext)
            // Habits no longer run 21-day cycles, so there is no nightly rollover to
            // materialise grace days or resets: cancel the periodic work older
            // installs enqueued.
            WorkManager.getInstance(appContext).cancelUniqueWork("habits-rollover")
            // Full build: the periodic update check (onStart checks now if one is due). Play: nothing.
            Updates.onAppStart(appContext)
        }
    }

    fun setExchangeRatesWorker() {
        if (ExchangeRatesWorker.shouldFetchRates(prefs)) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            
            val initialDelay = calculateInitialDelayTo6AM()
            
            val workRequest = PeriodicWorkRequestBuilder<ExchangeRatesWorker>(24, java.util.concurrent.TimeUnit.HOURS)
                .setInitialDelay(initialDelay, java.util.concurrent.TimeUnit.MILLISECONDS)
                .setConstraints(constraints)
                .build()
            
            WorkManager
                .getInstance(appContext)
                .enqueueUniquePeriodicWork(
                    Constants.EXCHANGE_RATES_WORKER_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    workRequest
                )
        }
    }

    private fun calculateInitialDelayTo6AM(): Long {
        val now = Calendar.getInstance()
        val targetTime = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 6)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (before(now)) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        return targetTime.timeInMillis - now.timeInMillis
    }

    /**
     * Safety net only: every logged spend already syncs its week, and the
     * Spending page syncs when opened, so once a day is enough. UPDATE moves
     * existing installs off the old 6 h interval without resetting its timing.
     */
    fun setSpentsSyncWorker() {
        val workRequest = PeriodicWorkRequestBuilder<SpentsSyncWorker>(
            24, java.util.concurrent.TimeUnit.HOURS
        )
            .setBackoffCriteria(BackoffPolicy.LINEAR, 15, java.util.concurrent.TimeUnit.MINUTES)
            .build()
        WorkManager
            .getInstance(appContext)
            .enqueueUniquePeriodicWork(
                Constants.SPENTS_SYNC_WORKER_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                workRequest
            )
    }

    fun rebuildSpentsDatabase() {
        val workRequest = OneTimeWorkRequestBuilder<SpentsSyncWorker>()
            .setInputData(SpentsSyncWorker.rebuildData())
            .build()
        WorkManager
            .getInstance(appContext)
            .enqueueUniqueWork(
                Constants.SPENTS_SYNC_REBUILD_NAME,
                ExistingWorkPolicy.REPLACE,
                workRequest
            )
    }

    /**
     * Daily Drive backup. Scheduling lives on the worker so the Settings toggle
     * can reschedule through the same path.
     */
    fun setBackupWorker() {
        com.vkpdeveloper.ftw.backup.BackupWorker.schedule(appContext)
        // A phone that was off or flat at 3am has no backup for today and would
        // otherwise wait until tomorrow's slot. Catch it up now instead.
        com.vkpdeveloper.ftw.backup.BackupWorker.catchUpIfMissed(appContext)
    }
}

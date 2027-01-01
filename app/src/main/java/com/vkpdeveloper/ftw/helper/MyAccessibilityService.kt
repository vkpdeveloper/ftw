package com.vkpdeveloper.ftw.helper

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.LruCache
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.applock.AppLock
import com.vkpdeveloper.ftw.applock.AppLockActivity
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.PhoneControlService
import com.vkpdeveloper.ftw.notifications.NotificationShade
import com.vkpdeveloper.ftw.pausedapps.PausedAppActivity
import com.vkpdeveloper.ftw.pausedapps.PausedAppGate
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore

/**
 * CalmOS's one accessibility service, behind one switch in Android's
 * Accessibility settings. Here: double-tap to lock, lock and screenshot
 * commands, app lock, paused apps and deep mode. Its base,
 * [PhoneControlService], adds control from computers, AI agents and
 * confirming CalmOS's own screen-share dialog, each gated in CalmOS.
 */
class MyAccessibilityService : PhoneControlService() {

    private val commandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != SystemCommandHelper.BROADCAST_ACTION) return
            val action = intent.getIntExtra(SystemCommandHelper.EXTRA_GLOBAL_ACTION, -1)
            if (action < 0) return
            performGlobalActionSafe(action)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    /**
     * App lock: locking the phone ends every unlock. A locked app left in
     * front is covered right away, so it is locked before the screen is back.
     */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_SCREEN_OFF) return
            NotificationShade.onScreenOff()
            AppLock.sessions.screenOff()
            foregroundPackage?.takeIf { it != packageName }?.let(::enforceLock)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        registerCommandReceiver()
        registerScreenOffReceiver()
        AppLock.tracking = true
        NotificationShade.onServiceConnected()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AppLock.tracking = false
        NotificationShade.onServiceDisconnected()
        unregisterReceiverSafe(commandReceiver)
        unregisterReceiverSafe(screenOffReceiver)
        return super.onUnbind(intent)
    }

    private val pausedApps by lazy { PausedAppsStore(this) }
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Watches which app is in front, for app lock and paused apps. Only the
     * window's package and class names are read; no screen content.
     *
     * Only an activity counts as moving to another app. Popups, dialogs and
     * overlays such as chat heads float over the app in front, so they
     * neither start its grace nor end a paused app's open window. A locked
     * app's own windows still raise the lock.
     *
     * Deep mode goes first: a blocked app opened from somewhere other than
     * FTW (recents, a notification, a link) is sent home.
     *
     * App lock goes next: a locked app gets the lock screen, and only once
     * it is unlocked does the paused-app gate apply. Paused apps: whenever a
     * paused app comes to the foreground before its wait is over, show the
     * wait screen over it. While an unlocked paused app is in front, a
     * re-check is scheduled for the moment its open window ends, so the app is
     * also closed when the user simply stays in it.
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        super.onAccessibilityEvent(event)
        // Other events come in only while an agent uses the phone or a share waits; they are the base's.
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val keyboard = currentKeyboard()
        NotificationShade.onWindowEvent(this, event, keyboard)
        if (Prefs(this).deepModeActive) watchDeepModeEnd()
        val foreground = event.packageName?.toString() ?: return
        // System UI windows (keyboard, status bar, recents) overlay the app
        // without replacing it, so they do not change what counts as foreground.
        if (foreground in IGNORED_PACKAGES || foreground == keyboard) return
        // The lock screen and its prompt cover a locked app; the user hasn't left it.
        if (foreground == packageName && AppLockActivity.covers(event.className)) return
        if (isActivity(foreground, event.className)) {
            foregroundPackage = foreground
            mainHandler.removeCallbacks(openWindowCheck)
            AppLock.sessions.foreground(foreground, AppLock.now(), AppLock.graceMillis(this))
        }
        if (foreground == packageName) return
        if (enforceDeepMode(foreground)) return
        if (enforceLock(foreground)) return
        enforcePause(foreground)
    }

    /**
     * Covers a blocked app during deep mode with a screen that says when it
     * opens again; its one button goes home. Raised over the app rather than
     * after sending it home, so the app's own follow-up windows can't hide it:
     * each one only raises it again. True when it did.
     */
    private fun enforceDeepMode(foreground: String): Boolean {
        if (!DeepModeManager.isBlockedApp(foreground) || !DeepModeManager.isActive(this)) return false
        val label = appLabel(foreground)
        try {
            startActivity(DeepModeBlockedActivity.intent(this, label))
        } catch (e: Exception) {
            performGlobalActionSafe(GLOBAL_ACTION_HOME)
            showToast(DeepModeManager.blockedMessage(this, label))
        }
        return true
    }

    private val deepModeEndCheck = Runnable {
        deepModeCheckFor = null
        DeepModeManager.endIfDue(this)
    }

    /** The end time [deepModeEndCheck] is posted for, so window events don't repost it each time. */
    private var deepModeCheckFor: Long? = null

    /**
     * The end alarm is inexact, so while the phone is in use the service
     * ends the session itself at the minute it is due.
     */
    private fun watchDeepModeEnd() {
        val endsAt = DeepModeManager.endsAt(this)
        if (endsAt != null && endsAt == deepModeCheckFor) return
        mainHandler.removeCallbacks(deepModeEndCheck)
        deepModeCheckFor = endsAt
        endsAt ?: return
        mainHandler.postDelayed(deepModeEndCheck, (endsAt - System.currentTimeMillis()).coerceAtLeast(0L))
    }

    /** Raises the lock screen over [foreground] when it is locked. True when it did. */
    private fun enforceLock(foreground: String): Boolean {
        if (!AppLock.needsUnlock(this, foreground)) return false
        try {
            startActivity(AppLockActivity.intent(this, foreground, appLabel(foreground), null, openAfter = false))
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return true
    }

    private fun appLabel(packageName: String): String? = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    }.getOrNull()

    private val activityClasses = LruCache<String, Boolean>(256)

    /**
     * Whether the window is an activity. A package FTW can't look into (say
     * one only in a work profile) counts as one: when unsure, treat it as
     * leaving, which only starts the grace sooner.
     */
    private fun isActivity(packageName: String, className: CharSequence?): Boolean {
        val name = className?.toString() ?: return false
        val key = "$packageName/$name"
        activityClasses[key]?.let { return it }
        val found = runCatching { packageManager.getActivityInfo(ComponentName(packageName, name), 0) }.isSuccess ||
            runCatching { packageManager.getPackageInfo(packageName, 0) }.isFailure
        activityClasses.put(key, found)
        return found
    }

    /** Package of the keyboard in use, whichever it is. */
    private fun currentKeyboard(): String? =
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/')

    private val openWindowCheck = Runnable {
        foregroundPackage?.let(::enforcePause)
    }

    private fun enforcePause(foreground: String) {
        // Nothing else applies an unpause that came due while the launcher was out of sight.
        pausedApps.applyDueChanges()
        if (!pausedApps.isPaused(foreground)) return
        val state = pausedApps.state(foreground)
        if (state is PausedAppGate.State.Unlocked) {
            val delay = (state.untilMillis - System.currentTimeMillis()).coerceAtLeast(0L)
            mainHandler.postDelayed(openWindowCheck, delay + 250L)
            return
        }

        // The wait screen is raised over the paused app rather than sending
        // the user home first: a HOME action here races the launcher's own
        // singleTask HOME activity and closes the wait screen a frame later.
        try {
            startActivity(PausedAppActivity.intent(this, foreground, appLabel(foreground), null, fromService = true))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }


    private companion object {
        /**
         * The app in front at the last window change. Kept outside the
         * instance because Android builds a new service each time it rebinds
         * it (another accessibility client such as a UI test tool can force
         * that), and the screen-off cover still has to know what was in front.
         */
        @Volatile
        var foregroundPackage: String? = null


        val IGNORED_PACKAGES = setOf(
            "com.android.systemui",
            "com.google.android.inputmethod.latin",
            "android",
        )
    }

    private fun registerCommandReceiver() {
        val filter = IntentFilter(SystemCommandHelper.BROADCAST_ACTION)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(commandReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(commandReceiver, filter)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun registerScreenOffReceiver() {
        try {
            // Not exported still hears the system's own broadcasts.
            ContextCompat.registerReceiver(
                this,
                screenOffReceiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun unregisterReceiverSafe(receiver: BroadcastReceiver) {
        try {
            unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun performGlobalActionSafe(action: Int) {
        try {
            // The lock and screenshot actions are only available on API 28+.
            // Older OSs simply ignore them, but we still guard to avoid log spam.
            if (action == GLOBAL_ACTION_LOCK_SCREEN || action == GLOBAL_ACTION_TAKE_SCREENSHOT) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
            }
            performGlobalAction(action)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}

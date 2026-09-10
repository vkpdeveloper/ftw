package com.vkpdeveloper.ftw.helper

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import com.vkpdeveloper.ftw.pausedapps.PausedAppActivity
import com.vkpdeveloper.ftw.pausedapps.PausedAppGate
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore

class MyAccessibilityService : AccessibilityService() {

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

    override fun onServiceConnected() {
        super.onServiceConnected()
        registerCommandReceiver()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        unregisterCommandReceiverSafe()
        return super.onUnbind(intent)
    }

    private val pausedApps by lazy { PausedAppsStore(this) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private var foregroundPackage: String? = null

    /**
     * Paused apps: whenever a paused app comes to the foreground before its wait
     * is over, show the wait screen over it. Only the window's package name is
     * read; no screen content. While an unlocked paused app is in front, a
     * re-check is scheduled for the moment its open window ends, so the app is
     * also closed when the user simply stays in it.
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val foreground = event.packageName?.toString() ?: return
        // System UI windows (keyboard, status bar, recents) overlay the app
        // without replacing it, so they do not change what counts as foreground.
        if (foreground in IGNORED_PACKAGES) return
        foregroundPackage = foreground
        mainHandler.removeCallbacks(openWindowCheck)
        if (foreground == packageName) return
        enforcePause(foreground)
    }

    private val openWindowCheck = Runnable {
        foregroundPackage?.let(::enforcePause)
    }

    private fun enforcePause(foreground: String) {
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
        val label = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(foreground, 0)).toString()
        }.getOrNull()
        try {
            startActivity(PausedAppActivity.intent(this, foreground, label, null, fromService = true))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onInterrupt() {}

    private companion object {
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

    private fun unregisterCommandReceiverSafe() {
        try {
            unregisterReceiver(commandReceiver)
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

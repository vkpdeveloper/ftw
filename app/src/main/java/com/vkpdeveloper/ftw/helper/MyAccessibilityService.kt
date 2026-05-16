package com.vkpdeveloper.ftw.helper

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.agentic.triggers.AppLaunchObserver
import com.vkpdeveloper.ftw.data.Prefs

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
        Prefs(applicationContext).lockModeOn = true
        registerCommandReceiver()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        unregisterCommandReceiverSafe()
        return super.onUnbind(intent)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        try {
            // Foreground-app workflow triggers.
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                val pkg = event.packageName?.toString()
                if (!pkg.isNullOrBlank() && pkg != "android" && pkg != "com.android.systemui") {
                    AppLaunchObserver.onForegroundChanged(applicationContext, pkg)
                }
            }

            val source: AccessibilityNodeInfo = event.source ?: return
            if ((source.className == "android.widget.FrameLayout") and
                (source.contentDescription == getString(R.string.lock_layout_description))
            )
                performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } catch (e: Exception) {
            return
        }
    }

    override fun onInterrupt() {}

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

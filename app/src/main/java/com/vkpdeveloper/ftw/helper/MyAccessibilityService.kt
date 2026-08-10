package com.vkpdeveloper.ftw.helper

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.view.accessibility.AccessibilityEvent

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

    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit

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

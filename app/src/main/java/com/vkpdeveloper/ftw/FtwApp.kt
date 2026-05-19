package com.vkpdeveloper.ftw

import android.app.Application
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.agentic.triggers.SystemEventReceiver
import com.vkpdeveloper.ftw.agentic.triggers.TimeWorkflowScheduler
import com.vkpdeveloper.ftw.ai.AiAppDetector
import com.vkpdeveloper.ftw.clipboard.ClipboardWatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Process-wide setup. Loads the workflow registry into memory, registers
 * the runtime broadcast receivers (charger/headset/screen/bluetooth — all
 * implicit-broadcast-restricted, so manifest registration doesn't deliver
 * them), and re-arms time triggers.
 */
class FtwApp : Application() {

    private val receiver = SystemEventReceiver()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        registerSystemEventReceiver()
        ClipboardWatcher.start(this)
        scope.launch {
            AiAppDetector.scan(this@FtwApp)
            WorkflowRegistry.reload(this@FtwApp)
            TimeWorkflowScheduler.rescheduleAll(this@FtwApp)
        }
        // Re-arm time alarms whenever the workflow set changes.
        WorkflowRegistry.listeners.add {
            TimeWorkflowScheduler.rescheduleAll(this@FtwApp)
        }
    }

    private fun registerSystemEventReceiver() {
        val filter = IntentFilter().apply {
            SystemEventReceiver.ACTIONS.forEach { addAction(it) }
            // Audio-becoming-noisy needs a default-priority filter — same as headset_plug.
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(receiver, filter)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}

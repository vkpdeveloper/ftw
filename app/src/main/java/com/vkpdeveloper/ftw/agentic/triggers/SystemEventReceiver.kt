package com.vkpdeveloper.ftw.agentic.triggers

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import com.vkpdeveloper.ftw.agentic.Workflow
import com.vkpdeveloper.ftw.agentic.WorkflowEngine
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.agentic.WorkflowTrigger

/**
 * Catch-all runtime receiver for the implicit-broadcast-restricted system
 * events the engine cares about. Registered from [com.vkpdeveloper.ftw.FtwApp]
 * for the whole process lifetime — Android won't deliver these via the
 * manifest on O+.
 *
 * Bluetooth ACL events require the runtime BLUETOOTH_CONNECT permission on
 * Android 12+; if the user hasn't granted it we still register because the
 * receiver is harmless without those broadcasts.
 */
class SystemEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        val action = intent?.action ?: return
        val triggers: List<Workflow> = when (action) {
            Intent.ACTION_POWER_CONNECTED -> WorkflowRegistry.workflowsFor {
                it.trigger is WorkflowTrigger.ChargerConnected
            }
            Intent.ACTION_POWER_DISCONNECTED -> WorkflowRegistry.workflowsFor {
                it.trigger is WorkflowTrigger.ChargerDisconnected
            }
            Intent.ACTION_HEADSET_PLUG -> {
                val state = intent.getIntExtra("state", -1)
                val want = if (state == 1) WorkflowTrigger.HeadsetPluggedIn else WorkflowTrigger.HeadsetUnplugged
                WorkflowRegistry.workflowsFor { it.trigger == want }
            }
            Intent.ACTION_SCREEN_ON -> WorkflowRegistry.workflowsFor {
                it.trigger is WorkflowTrigger.ScreenOn
            }
            Intent.ACTION_SCREEN_OFF -> WorkflowRegistry.workflowsFor {
                it.trigger is WorkflowTrigger.ScreenOff
            }
            Intent.ACTION_USER_PRESENT -> WorkflowRegistry.workflowsFor {
                it.trigger is WorkflowTrigger.DeviceUnlocked
            }
            AudioManager.ACTION_AUDIO_BECOMING_NOISY -> WorkflowRegistry.workflowsFor {
                it.trigger is WorkflowTrigger.HeadsetUnplugged
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> bluetoothTriggers(intent, connected = true)
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> bluetoothTriggers(intent, connected = false)
            else -> emptyList()
        }
        triggers.forEach { WorkflowEngine.run(ctx, it) }
    }

    private fun bluetoothTriggers(intent: Intent, connected: Boolean): List<Workflow> {
        val device: BluetoothDevice? = @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        val address = device?.address.orEmpty()
        return WorkflowRegistry.workflowsFor { wf ->
            val t = wf.trigger
            when {
                connected && t is WorkflowTrigger.BluetoothConnected ->
                    t.deviceAddress.isBlank() || t.deviceAddress.equals(address, ignoreCase = true)
                !connected && t is WorkflowTrigger.BluetoothDisconnected ->
                    t.deviceAddress.isBlank() || t.deviceAddress.equals(address, ignoreCase = true)
                else -> false
            }
        }
    }

    companion object {
        val ACTIONS = listOf(
            Intent.ACTION_POWER_CONNECTED,
            Intent.ACTION_POWER_DISCONNECTED,
            Intent.ACTION_HEADSET_PLUG,
            Intent.ACTION_SCREEN_ON,
            Intent.ACTION_SCREEN_OFF,
            Intent.ACTION_USER_PRESENT,
            AudioManager.ACTION_AUDIO_BECOMING_NOISY,
            BluetoothDevice.ACTION_ACL_CONNECTED,
            BluetoothDevice.ACTION_ACL_DISCONNECTED,
        )
    }
}

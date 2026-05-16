package com.vkpdeveloper.ftw.ui

import com.vkpdeveloper.ftw.agentic.WorkflowAction
import com.vkpdeveloper.ftw.agentic.WorkflowTrigger

/**
 * Plain-string labels for the workflow editor. Centralised so the list
 * row and the editor agree on naming.
 */
internal object WorkflowEditorViews {

    fun triggerLabelForType(type: String): String = when (type) {
        "manual" -> "Manual (palette)"
        "time" -> "Time of day"
        "chargerConnected" -> "Charger connected"
        "chargerDisconnected" -> "Charger disconnected"
        "headsetPluggedIn" -> "Headset plugged in"
        "headsetUnplugged" -> "Headset unplugged"
        "bluetoothConnected" -> "Bluetooth connected"
        "bluetoothDisconnected" -> "Bluetooth disconnected"
        "screenOn" -> "Screen on"
        "screenOff" -> "Screen off"
        "deviceUnlocked" -> "Device unlocked"
        "bootCompleted" -> "Boot completed"
        "appLaunched" -> "App launched"
        "appClosed" -> "App closed"
        else -> type
    }

    fun triggerLabel(trigger: WorkflowTrigger): String = when (trigger) {
        WorkflowTrigger.Manual -> triggerLabelForType("manual")
        is WorkflowTrigger.TimeOfDay -> "${triggerLabelForType("time")} ${"%02d:%02d".format(trigger.minuteOfDay / 60, trigger.minuteOfDay % 60)}"
        WorkflowTrigger.ChargerConnected -> triggerLabelForType("chargerConnected")
        WorkflowTrigger.ChargerDisconnected -> triggerLabelForType("chargerDisconnected")
        WorkflowTrigger.HeadsetPluggedIn -> triggerLabelForType("headsetPluggedIn")
        WorkflowTrigger.HeadsetUnplugged -> triggerLabelForType("headsetUnplugged")
        is WorkflowTrigger.BluetoothConnected -> "Bluetooth connected" +
            if (trigger.deviceAddress.isNotBlank()) " · ${trigger.deviceAddress}" else ""
        is WorkflowTrigger.BluetoothDisconnected -> "Bluetooth disconnected" +
            if (trigger.deviceAddress.isNotBlank()) " · ${trigger.deviceAddress}" else ""
        WorkflowTrigger.ScreenOn -> triggerLabelForType("screenOn")
        WorkflowTrigger.ScreenOff -> triggerLabelForType("screenOff")
        WorkflowTrigger.DeviceUnlocked -> triggerLabelForType("deviceUnlocked")
        WorkflowTrigger.BootCompleted -> triggerLabelForType("bootCompleted")
        is WorkflowTrigger.AppLaunched -> "App launched · ${trigger.packageName}"
        is WorkflowTrigger.AppClosed -> "App closed · ${trigger.packageName}"
    }

    fun actionLabelForType(type: String): String = when (type) {
        "launchApp" -> "Launch app"
        "openUrl" -> "Open URL / deeplink"
        "systemCommand" -> "System command"
        "delay" -> "Delay"
        "runWorkflow" -> "Run workflow"
        "dial" -> "Dial number"
        "sms" -> "SMS"
        "toast" -> "Toast"
        else -> type
    }

    fun actionParamHint(type: String): String = when (type) {
        "launchApp" -> "Package name"
        "openUrl" -> "URI (https://, geo:, spotify:, …)"
        "systemCommand" -> "Command id (torch_toggle, lock, …)"
        "delay" -> "Milliseconds"
        "runWorkflow" -> "Target workflow id"
        "dial" -> "Phone number"
        "sms" -> "phone|body (pipe-separated)"
        "toast" -> "Message"
        else -> "param"
    }

    fun actionParamValue(action: WorkflowAction): String = when (action) {
        is WorkflowAction.LaunchApp -> action.packageName
        is WorkflowAction.OpenUrl -> action.uri
        is WorkflowAction.SystemCommand -> action.id
        is WorkflowAction.Delay -> action.millis.toString()
        is WorkflowAction.RunWorkflow -> action.workflowId
        is WorkflowAction.Dial -> action.phone
        is WorkflowAction.Sms -> if (action.body.isBlank()) action.phone else "${action.phone}|${action.body}"
        is WorkflowAction.Toast -> action.message
    }
}

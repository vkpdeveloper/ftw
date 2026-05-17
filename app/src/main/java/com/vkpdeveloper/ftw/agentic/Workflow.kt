package com.vkpdeveloper.ftw.agentic

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Tasker-lite automation. A workflow is a named list of [WorkflowAction]s
 * fired by exactly one [WorkflowTrigger]. Persisted in `config.json` under
 * the `workflows` key — same mirror-and-refresh story as the rest of the
 * config.
 */
data class Workflow(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = true,
    val trigger: WorkflowTrigger,
    val actions: List<WorkflowAction>,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("enabled", enabled)
        .put("trigger", trigger.toJson())
        .put("actions", JSONArray().apply { actions.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(json: JSONObject): Workflow? {
            val name = json.optString("name").trim()
            if (name.isBlank()) return null
            val trigger = json.optJSONObject("trigger")?.let { WorkflowTrigger.fromJson(it) }
                ?: return null
            val actionsArr = json.optJSONArray("actions") ?: JSONArray()
            val actions = (0 until actionsArr.length()).mapNotNull { i ->
                actionsArr.optJSONObject(i)?.let { WorkflowAction.fromJson(it) }
            }
            if (actions.isEmpty()) return null
            return Workflow(
                id = json.optString("id").ifBlank { UUID.randomUUID().toString() },
                name = name,
                enabled = json.optBoolean("enabled", true),
                trigger = trigger,
                actions = actions,
            )
        }
    }
}

/** Discriminated by `type` field. */
sealed class WorkflowTrigger {
    abstract fun toJson(): JSONObject

    /** Manually run via drawer palette only. */
    object Manual : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject().put("type", "manual")
    }

    /** Wall-clock minute-of-day (0..1439), optional days-of-week bitmask. */
    data class TimeOfDay(
        val minuteOfDay: Int,
        /** Bitmask: Mon=1, Tue=2, Wed=4, Thu=8, Fri=16, Sat=32, Sun=64. 0 = every day. */
        val daysMask: Int = 0,
    ) : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "time")
            .put("minuteOfDay", minuteOfDay)
            .put("daysMask", daysMask)
    }

    object ChargerConnected : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject().put("type", "chargerConnected")
    }

    object ChargerDisconnected : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject().put("type", "chargerDisconnected")
    }

    object HeadsetPluggedIn : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject().put("type", "headsetPluggedIn")
    }

    object HeadsetUnplugged : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject().put("type", "headsetUnplugged")
    }

    /** [deviceAddress] blank = any device. */
    data class BluetoothConnected(val deviceAddress: String = "") : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "bluetoothConnected")
            .put("deviceAddress", deviceAddress)
    }

    data class BluetoothDisconnected(val deviceAddress: String = "") : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "bluetoothDisconnected")
            .put("deviceAddress", deviceAddress)
    }

    object ScreenOn : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject().put("type", "screenOn")
    }

    object ScreenOff : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject().put("type", "screenOff")
    }

    object DeviceUnlocked : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject().put("type", "deviceUnlocked")
    }

    object BootCompleted : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject().put("type", "bootCompleted")
    }

    /** Fired when foreground app changes to [packageName]. Requires accessibility svc. */
    data class AppLaunched(val packageName: String) : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "appLaunched")
            .put("packageName", packageName)
    }

    /** Fired when [packageName] leaves the foreground. */
    data class AppClosed(val packageName: String) : WorkflowTrigger() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "appClosed")
            .put("packageName", packageName)
    }

    companion object {
        fun fromJson(json: JSONObject): WorkflowTrigger? = when (json.optString("type")) {
            "manual" -> Manual
            "time" -> TimeOfDay(
                minuteOfDay = json.optInt("minuteOfDay", 0).coerceIn(0, 1439),
                daysMask = json.optInt("daysMask", 0),
            )
            "chargerConnected" -> ChargerConnected
            "chargerDisconnected" -> ChargerDisconnected
            "headsetPluggedIn" -> HeadsetPluggedIn
            "headsetUnplugged" -> HeadsetUnplugged
            "bluetoothConnected" -> BluetoothConnected(json.optString("deviceAddress"))
            "bluetoothDisconnected" -> BluetoothDisconnected(json.optString("deviceAddress"))
            "screenOn" -> ScreenOn
            "screenOff" -> ScreenOff
            "deviceUnlocked" -> DeviceUnlocked
            "bootCompleted" -> BootCompleted
            "appLaunched" -> json.optString("packageName").takeIf { it.isNotBlank() }?.let { AppLaunched(it) }
            "appClosed" -> json.optString("packageName").takeIf { it.isNotBlank() }?.let { AppClosed(it) }
            else -> null
        }

        val ALL_TYPES: List<String> = listOf(
            "manual", "time",
            "chargerConnected", "chargerDisconnected",
            "headsetPluggedIn", "headsetUnplugged",
            "bluetoothConnected", "bluetoothDisconnected",
            "screenOn", "screenOff", "deviceUnlocked", "bootCompleted",
            "appLaunched", "appClosed",
        )
    }
}

sealed class WorkflowAction {
    abstract fun toJson(): JSONObject

    /** Launch an app by package. Optional [activityClassName] for explicit component. */
    data class LaunchApp(val packageName: String, val activityClassName: String = "") : WorkflowAction() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "launchApp")
            .put("packageName", packageName)
            .put("activityClassName", activityClassName)
    }

    /** ACTION_VIEW on any URI: https, geo:, tel:, sms:, spotify:, etc. */
    data class OpenUrl(val uri: String) : WorkflowAction() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "openUrl")
            .put("uri", uri)
    }

    /** Reuse SystemCommandHelper id (lock, screenshot, torch, dnd_on, …). */
    data class SystemCommand(val id: String) : WorkflowAction() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "systemCommand")
            .put("id", id)
    }

    data class Delay(val millis: Long) : WorkflowAction() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "delay")
            .put("millis", millis)
    }

    /** Run another workflow by id. Avoid cycles — engine guards depth. */
    data class RunWorkflow(val workflowId: String) : WorkflowAction() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "runWorkflow")
            .put("workflowId", workflowId)
    }

    /** ACTION_DIAL with tel: URI. */
    data class Dial(val phone: String) : WorkflowAction() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "dial")
            .put("phone", phone)
    }

    /** ACTION_VIEW sms: pre-filled. */
    data class Sms(val phone: String, val body: String = "") : WorkflowAction() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "sms")
            .put("phone", phone)
            .put("body", body)
    }

    /** Toast a message — useful for debugging workflows. */
    data class Toast(val message: String) : WorkflowAction() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "toast")
            .put("message", message)
    }

    companion object {
        fun fromJson(json: JSONObject): WorkflowAction? = when (json.optString("type")) {
            "launchApp" -> json.optString("packageName").takeIf { it.isNotBlank() }?.let {
                LaunchApp(it, json.optString("activityClassName"))
            }
            "openUrl" -> json.optString("uri").takeIf { it.isNotBlank() }?.let { OpenUrl(it) }
            "systemCommand" -> json.optString("id").takeIf { it.isNotBlank() }?.let { SystemCommand(it) }
            "delay" -> Delay(json.optLong("millis", 0L).coerceAtLeast(0L))
            "runWorkflow" -> json.optString("workflowId").takeIf { it.isNotBlank() }?.let { RunWorkflow(it) }
            "dial" -> json.optString("phone").takeIf { it.isNotBlank() }?.let { Dial(it) }
            "sms" -> json.optString("phone").takeIf { it.isNotBlank() }?.let {
                Sms(it, json.optString("body"))
            }
            "toast" -> json.optString("message").takeIf { it.isNotBlank() }?.let { Toast(it) }
            else -> null
        }

        val ALL_TYPES: List<String> = listOf(
            "launchApp", "openUrl", "systemCommand", "delay",
            "runWorkflow", "dial", "sms", "toast",
        )
    }
}

data class WorkflowsConfig(val workflows: List<Workflow> = emptyList()) {
    fun toJson(): JSONArray = JSONArray().apply { workflows.forEach { put(it.toJson()) } }

    companion object {
        fun fromJson(array: JSONArray?): WorkflowsConfig {
            if (array == null) return WorkflowsConfig()
            val list = (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.let { Workflow.fromJson(it) }
            }
            // Defensive: a hand-edited config.json could end up with two
            // workflows sharing the same id (e.g. the user duplicated an
            // entry). LazyColumn keys must be unique, so rewrite duplicates
            // with a fresh UUID rather than crashing the editor screen.
            val seen = HashSet<String>()
            val deduped = list.map { wf ->
                if (seen.add(wf.id)) wf else wf.copy(id = UUID.randomUUID().toString()).also { seen.add(it.id) }
            }
            return WorkflowsConfig(deduped)
        }
    }
}

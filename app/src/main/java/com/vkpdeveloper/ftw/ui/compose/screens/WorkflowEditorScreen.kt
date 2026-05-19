package com.vkpdeveloper.ftw.ui.compose.screens

import android.content.Context
import androidx.appcompat.app.AlertDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.agentic.Workflow
import com.vkpdeveloper.ftw.agentic.WorkflowAction
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.agentic.WorkflowTrigger
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.WorkflowEditorViews
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SimpleTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private data class ActionRowState(
    val typeKey: String,
    val param: String,
)

@Composable
fun WorkflowEditorScreen(
    workflowId: String?,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val existing = remember(workflowId) {
        workflowId?.let { id -> WorkflowRegistry.snapshot().firstOrNull { it.id == id } }
    }

    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var enabled by remember { mutableStateOf(existing?.enabled ?: true) }

    val initialTrigger = existing?.trigger ?: WorkflowTrigger.Manual
    var triggerType by remember { mutableStateOf(typeKey(initialTrigger)) }
    var triggerExtra1 by remember { mutableStateOf(initialTriggerExtra1(initialTrigger)) }
    var triggerExtra2 by remember { mutableStateOf(initialTriggerExtra2(initialTrigger)) }

    val initialActions = (existing?.actions ?: listOf(WorkflowAction.Toast("hello"))).map {
        ActionRowState(typeKey(it), WorkflowEditorViews.actionParamValue(it))
    }
    val actionRows = remember { mutableStateListOf<ActionRowState>().apply { addAll(initialActions) } }
    val statusBarsPadding = WindowInsets.statusBars.asPaddingValues()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = statusBarsPadding.calculateTopPadding() + 3.dp, bottom = 28.dp),
    ) {
        // Header row
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            FtwText(
                text = "EDIT WORKFLOW",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clickable {
                        save(
                            context = context,
                            existingId = existing?.id,
                            name = name,
                            enabled = enabled,
                            triggerType = triggerType,
                            triggerExtra1 = triggerExtra1,
                            triggerExtra2 = triggerExtra2,
                            actionRows = actionRows.toList(),
                            scope = scope,
                            onDone = onDone,
                        )
                    }
                    .padding(8.dp)
            ) {
                FtwText(text = "SAVE", style = FtwTheme.typography.textSmallBold)
            }
            if (existing != null) {
                Box(
                    modifier = Modifier
                        .clickable {
                            scope.launch {
                                val next = WorkflowRegistry.snapshot().filterNot { it.id == existing.id }
                                withContext(Dispatchers.IO) {
                                    WorkflowRegistry.replaceAll(context, next)
                                }
                                onDone()
                            }
                        }
                        .padding(8.dp)
                ) {
                    FtwText(
                        text = "DELETE",
                        style = FtwTheme.typography.textSmallBold,
                        color = FtwTheme.colors.primaryTrans80,
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        SimpleTextField(
            value = name,
            onValueChange = { name = it },
            placeholder = "Name",
            capitalization = KeyboardCapitalization.Words,
        )

        Spacer(Modifier.height(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            FtwText(
                text = "Enabled",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }

        Spacer(Modifier.height(24.dp))
        FtwText(text = "TRIGGER", style = FtwTheme.typography.textSmallBold)
        Spacer(Modifier.height(8.dp))

        // Trigger type picker
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    val types = WorkflowTrigger.ALL_TYPES
                    val labels = types.map { WorkflowEditorViews.triggerLabelForType(it) }
                    val current = types.indexOf(triggerType).coerceAtLeast(0)
                    AlertDialog.Builder(context)
                        .setTitle("Trigger")
                        .setSingleChoiceItems(labels.toTypedArray(), current) { dialog, which ->
                            triggerType = types[which]
                            triggerExtra1 = ""
                            triggerExtra2 = ""
                            dialog.dismiss()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
                .padding(12.dp)
        ) {
            FtwText(
                text = WorkflowEditorViews.triggerLabelForType(triggerType),
                style = FtwTheme.typography.textSmall,
            )
        }

        // Trigger extras based on type
        when (triggerType) {
            "time" -> {
                Spacer(Modifier.height(8.dp))
                SimpleTextField(
                    value = triggerExtra1,
                    onValueChange = { triggerExtra1 = it },
                    placeholder = "HH:MM (24h, e.g. 08:30)",
                )
                Spacer(Modifier.height(8.dp))
                SimpleTextField(
                    value = triggerExtra2,
                    onValueChange = { triggerExtra2 = it },
                    placeholder = "Days mask (0=daily, Mon=1+Tue=2+…, Sun=64)",
                    keyboardType = KeyboardType.Number,
                )
            }
            "bluetoothConnected", "bluetoothDisconnected" -> {
                Spacer(Modifier.height(8.dp))
                SimpleTextField(
                    value = triggerExtra1,
                    onValueChange = { triggerExtra1 = it },
                    placeholder = "Device MAC (blank = any)",
                )
            }
            "appLaunched", "appClosed" -> {
                Spacer(Modifier.height(8.dp))
                SimpleTextField(
                    value = triggerExtra1,
                    onValueChange = { triggerExtra1 = it },
                    placeholder = "App package (e.g. com.spotify.music)",
                )
            }
        }

        Spacer(Modifier.height(24.dp))
        FtwText(text = "ACTIONS", style = FtwTheme.typography.textSmallBold)
        Spacer(Modifier.height(8.dp))

        actionRows.forEachIndexed { index, row ->
            ActionRow(
                row = row,
                context = context,
                onTypeChange = { newType ->
                    actionRows[index] = row.copy(typeKey = newType, param = "")
                },
                onParamChange = { actionRows[index] = row.copy(param = it) },
                onRemove = { actionRows.removeAt(index) },
            )
            Spacer(Modifier.height(8.dp))
        }

        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .clickable { actionRows.add(ActionRowState("toast", "")) }
                .padding(8.dp)
        ) {
            FtwText(text = "+ ADD ACTION", style = FtwTheme.typography.textSmallBold)
        }
    }
}

@Composable
private fun ActionRow(
    row: ActionRowState,
    context: Context,
    onTypeChange: (String) -> Unit,
    onParamChange: (String) -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(FtwTheme.colors.primaryShade)
            .padding(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clickable {
                        val types = WorkflowAction.ALL_TYPES
                        val labels = types.map { WorkflowEditorViews.actionLabelForType(it) }
                        val current = types.indexOf(row.typeKey).coerceAtLeast(0)
                        AlertDialog.Builder(context)
                            .setTitle("Action")
                            .setSingleChoiceItems(labels.toTypedArray(), current) { dialog, which ->
                                onTypeChange(types[which])
                                dialog.dismiss()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    .padding(8.dp)
            ) {
                FtwText(
                    text = WorkflowEditorViews.actionLabelForType(row.typeKey),
                    style = FtwTheme.typography.textSmall,
                )
            }
            Box(
                modifier = Modifier.clickable(onClick = onRemove).padding(8.dp)
            ) {
                FtwText(
                    text = "✕",
                    style = FtwTheme.typography.textSmallBold,
                    color = FtwTheme.colors.primaryTrans80,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        SimpleTextField(
            value = row.param,
            onValueChange = onParamChange,
            placeholder = WorkflowEditorViews.actionParamHint(row.typeKey),
        )
    }
}

private fun typeKey(trigger: WorkflowTrigger): String = when (trigger) {
    WorkflowTrigger.Manual -> "manual"
    is WorkflowTrigger.TimeOfDay -> "time"
    WorkflowTrigger.ChargerConnected -> "chargerConnected"
    WorkflowTrigger.ChargerDisconnected -> "chargerDisconnected"
    WorkflowTrigger.HeadsetPluggedIn -> "headsetPluggedIn"
    WorkflowTrigger.HeadsetUnplugged -> "headsetUnplugged"
    is WorkflowTrigger.BluetoothConnected -> "bluetoothConnected"
    is WorkflowTrigger.BluetoothDisconnected -> "bluetoothDisconnected"
    WorkflowTrigger.ScreenOn -> "screenOn"
    WorkflowTrigger.ScreenOff -> "screenOff"
    WorkflowTrigger.DeviceUnlocked -> "deviceUnlocked"
    WorkflowTrigger.BootCompleted -> "bootCompleted"
    is WorkflowTrigger.AppLaunched -> "appLaunched"
    is WorkflowTrigger.AppClosed -> "appClosed"
}

private fun typeKey(action: WorkflowAction): String = when (action) {
    is WorkflowAction.LaunchApp -> "launchApp"
    is WorkflowAction.OpenUrl -> "openUrl"
    is WorkflowAction.SystemCommand -> "systemCommand"
    is WorkflowAction.Delay -> "delay"
    is WorkflowAction.RunWorkflow -> "runWorkflow"
    is WorkflowAction.Dial -> "dial"
    is WorkflowAction.Sms -> "sms"
    is WorkflowAction.Toast -> "toast"
}

private fun initialTriggerExtra1(trigger: WorkflowTrigger): String = when (trigger) {
    is WorkflowTrigger.TimeOfDay ->
        "%02d:%02d".format(trigger.minuteOfDay / 60, trigger.minuteOfDay % 60)
    is WorkflowTrigger.BluetoothConnected -> trigger.deviceAddress
    is WorkflowTrigger.BluetoothDisconnected -> trigger.deviceAddress
    is WorkflowTrigger.AppLaunched -> trigger.packageName
    is WorkflowTrigger.AppClosed -> trigger.packageName
    else -> ""
}

private fun initialTriggerExtra2(trigger: WorkflowTrigger): String = when (trigger) {
    is WorkflowTrigger.TimeOfDay -> trigger.daysMask.toString()
    else -> ""
}

private fun save(
    context: Context,
    existingId: String?,
    name: String,
    enabled: Boolean,
    triggerType: String,
    triggerExtra1: String,
    triggerExtra2: String,
    actionRows: List<ActionRowState>,
    scope: kotlinx.coroutines.CoroutineScope,
    onDone: () -> Unit,
) {
    val trimmedName = name.trim()
    if (trimmedName.isBlank()) {
        context.showToast("Name required")
        return
    }
    val trigger = buildTrigger(triggerType, triggerExtra1, triggerExtra2) ?: run {
        context.showToast("Trigger params invalid")
        return
    }
    val actions = actionRows.mapNotNull { buildAction(it) }
    if (actions.isEmpty()) {
        context.showToast("Add at least one action")
        return
    }
    val id = existingId ?: UUID.randomUUID().toString()
    val wf = Workflow(id = id, name = trimmedName, enabled = enabled, trigger = trigger, actions = actions)
    val current = WorkflowRegistry.snapshot()
    val next = if (current.any { it.id == id }) {
        current.map { if (it.id == id) wf else it }
    } else {
        current + wf
    }
    scope.launch {
        val ok = withContext(Dispatchers.IO) {
            WorkflowRegistry.replaceAll(context, next)
        }
        if (ok) onDone()
        else context.showToast("Save failed — set FTW Root in Settings first")
    }
}

private fun buildTrigger(type: String, extra1: String, extra2: String): WorkflowTrigger? = when (type) {
    "manual" -> WorkflowTrigger.Manual
    "time" -> {
        val parts = extra1.trim().split(":")
        if (parts.size != 2) null
        else {
            val h = parts[0].toIntOrNull()
            val m = parts[1].toIntOrNull()
            if (h == null || m == null || h !in 0..23 || m !in 0..59) null
            else WorkflowTrigger.TimeOfDay(h * 60 + m, extra2.trim().toIntOrNull() ?: 0)
        }
    }
    "chargerConnected" -> WorkflowTrigger.ChargerConnected
    "chargerDisconnected" -> WorkflowTrigger.ChargerDisconnected
    "headsetPluggedIn" -> WorkflowTrigger.HeadsetPluggedIn
    "headsetUnplugged" -> WorkflowTrigger.HeadsetUnplugged
    "bluetoothConnected" -> WorkflowTrigger.BluetoothConnected(extra1)
    "bluetoothDisconnected" -> WorkflowTrigger.BluetoothDisconnected(extra1)
    "screenOn" -> WorkflowTrigger.ScreenOn
    "screenOff" -> WorkflowTrigger.ScreenOff
    "deviceUnlocked" -> WorkflowTrigger.DeviceUnlocked
    "bootCompleted" -> WorkflowTrigger.BootCompleted
    "appLaunched" -> extra1.takeIf { it.isNotBlank() }?.let { WorkflowTrigger.AppLaunched(it) }
    "appClosed" -> extra1.takeIf { it.isNotBlank() }?.let { WorkflowTrigger.AppClosed(it) }
    else -> null
}

private fun buildAction(row: ActionRowState): WorkflowAction? {
    val param = row.param
    return when (row.typeKey) {
        "launchApp" -> param.takeIf { it.isNotBlank() }?.let { WorkflowAction.LaunchApp(it) }
        "openUrl" -> param.takeIf { it.isNotBlank() }?.let { WorkflowAction.OpenUrl(it) }
        "systemCommand" -> param.takeIf { it.isNotBlank() }?.let { WorkflowAction.SystemCommand(it) }
        "delay" -> WorkflowAction.Delay(param.toLongOrNull()?.coerceAtLeast(0L) ?: 0L)
        "runWorkflow" -> param.takeIf { it.isNotBlank() }?.let { WorkflowAction.RunWorkflow(it) }
        "dial" -> param.takeIf { it.isNotBlank() }?.let { WorkflowAction.Dial(it) }
        "sms" -> {
            val pipe = param.indexOf('|')
            val phone = if (pipe >= 0) param.substring(0, pipe) else param
            val body = if (pipe >= 0) param.substring(pipe + 1) else ""
            phone.takeIf { it.isNotBlank() }?.let { WorkflowAction.Sms(it, body) }
        }
        "toast" -> WorkflowAction.Toast(param)
        else -> null
    }
}

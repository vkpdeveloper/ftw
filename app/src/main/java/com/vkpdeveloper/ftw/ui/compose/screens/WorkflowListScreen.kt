package com.vkpdeveloper.ftw.ui.compose.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.agentic.Workflow
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.ui.WorkflowEditorViews
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun WorkflowListScreen(
    onAdd: () -> Unit,
    onEdit: (workflowId: String) -> Unit,
) {
    val context = LocalContext.current
    var workflows by remember { mutableStateOf(WorkflowRegistry.snapshot()) }

    DisposableEffect(Unit) {
        val listener: () -> Unit = { workflows = WorkflowRegistry.snapshot() }
        WorkflowRegistry.listeners.add(listener)
        onDispose { WorkflowRegistry.listeners.remove(listener) }
    }

    LaunchedEffect(Unit) {
        WorkflowRegistry.reload(context)
        workflows = WorkflowRegistry.snapshot()
    }

    val statusBarsPadding = WindowInsets.statusBars.asPaddingValues()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .padding(start = 20.dp, end = 20.dp, top = statusBarsPadding.calculateTopPadding() + 3.dp, bottom = 28.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(
                text = "WORKFLOWS",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clickable(onClick = onAdd)
                    .padding(8.dp),
            ) {
                FtwText(text = "+ NEW", style = FtwTheme.typography.textSmallBold)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (workflows.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                FtwText(
                    text = "No workflows yet. Tap + New to add one.",
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans80,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 32.dp),
            ) {
                items(workflows, key = { it.id }) { wf ->
                    WorkflowRow(
                        wf = wf,
                        onClick = { onEdit(wf.id) },
                        onToggle = { enabled ->
                            if (wf.enabled == enabled) return@WorkflowRow
                            val updated = workflows.map {
                                if (it.id == wf.id) it.copy(enabled = enabled) else it
                            }
                            MainScope().launch {
                                withContext(Dispatchers.IO) {
                                    WorkflowRegistry.replaceAll(context, updated)
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkflowRow(
    wf: Workflow,
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            FtwText(text = wf.name, style = FtwTheme.typography.textSmall)
            Spacer(modifier = Modifier.height(2.dp))
            FtwText(
                text = describeWorkflow(wf),
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                alpha = 0.7f,
            )
        }
        Switch(checked = wf.enabled, onCheckedChange = onToggle)
    }
}

private fun describeWorkflow(wf: Workflow): String {
    val triggerLabel = WorkflowEditorViews.triggerLabel(wf.trigger)
    val actionCount = wf.actions.size
    return "$triggerLabel · $actionCount step${if (actionCount == 1) "" else "s"}"
}

package com.vkpdeveloper.ftw.ui.compose.screens

import android.view.LayoutInflater
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.vkpdeveloper.ftw.databinding.FragmentWorkflowEditorBinding

/**
 * Workflow editor screen. The form has dynamic spinners (14+ trigger types,
 * 8+ action types, each with conditional sub-forms), so the existing XML
 * + imperative wiring is reused inside an AndroidView. The fragment is
 * still hosted in a ComposeView at the top level.
 */
@Composable
fun WorkflowEditorScreen(
    onBindView: (FragmentWorkflowEditorBinding) -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val binding = FragmentWorkflowEditorBinding.inflate(LayoutInflater.from(ctx))
                onBindView(binding)
                binding.root
            },
        )
    }
}

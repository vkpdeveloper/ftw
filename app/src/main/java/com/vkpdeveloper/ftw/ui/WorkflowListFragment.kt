package com.vkpdeveloper.ftw.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.screens.WorkflowListScreen
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

class WorkflowListFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            FtwTheme {
                WorkflowListScreen(
                    onAdd = { openEditor(null) },
                    onEdit = { id -> openEditor(id) },
                )
            }
        }
    }

    private fun openEditor(workflowId: String?) {
        val args = Bundle().apply { workflowId?.let { putString("workflowId", it) } }
        findNavController().navigate(R.id.action_workflowListFragment_to_workflowEditorFragment, args)
    }
}

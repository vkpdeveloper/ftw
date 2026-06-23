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
import com.vkpdeveloper.ftw.ui.compose.screens.HabitsListScreen
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

class HabitsListFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            FtwTheme {
                HabitsListScreen(
                    onAddHabit = { openEditor(null) },
                    onEditHabit = { id -> openEditor(id) },
                    onViewHistory = { id -> openHistory(id) },
                )
            }
        }
    }

    private fun openEditor(habitId: String?) {
        val args = Bundle().apply { habitId?.let { putString("habitId", it) } }
        findNavController().navigate(R.id.action_habitsListFragment_to_habitEditorFragment, args)
    }

    private fun openHistory(habitId: String) {
        val args = Bundle().apply { putString("habitId", habitId) }
        findNavController().navigate(R.id.action_habitsListFragment_to_habitHistoryFragment, args)
    }
}

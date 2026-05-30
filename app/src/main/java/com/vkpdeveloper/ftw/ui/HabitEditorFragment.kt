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
import com.vkpdeveloper.ftw.ui.compose.screens.HabitEditorScreen
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

class HabitEditorFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        val habitId = arguments?.getString("habitId")
        setContent {
            FtwTheme {
                HabitEditorScreen(
                    habitId = habitId,
                    onDone = { findNavController().popBackStack() },
                    onViewHistory = { id ->
                        val args = Bundle().apply { putString("habitId", id) }
                        findNavController().navigate(
                            R.id.action_habitEditorFragment_to_habitHistoryFragment,
                            args,
                        )
                    },
                )
            }
        }
    }
}

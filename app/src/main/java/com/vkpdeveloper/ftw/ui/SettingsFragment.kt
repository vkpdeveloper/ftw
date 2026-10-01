package com.vkpdeveloper.ftw.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.fragment.findNavController
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.chatgpt.ChatGptViewModel
import com.vkpdeveloper.ftw.chatgpt.ChatGptActivity
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.BudgetReminderScheduler
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsScreen
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

/**
 * Settings, hosted by [SettingsActivity] rather than MainActivity — see that
 * class for why. [MainViewModel] here is scoped to the settings activity, so it
 * is a *different* instance from the home screen's; anything it changes travels
 * through Prefs, and HomeFragment re-reads on resume.
 */
class SettingsFragment : Fragment() {

    private val viewModel: MainViewModel by activityViewModels()
    private val chatGptViewModel: ChatGptViewModel by viewModels()
    private lateinit var prefs: Prefs

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            prefs.budgetReminderEnabled = true
            BudgetReminderScheduler.schedule(requireContext())
            requireContext().showToast(getString(R.string.budget_reminder_enabled))
        } else {
            requireContext().showToast(getString(R.string.budget_reminder_disabled))
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        prefs = Prefs(requireContext())
        viewModel.isFtwDefault()

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                FtwTheme {
                    val chatGptState by chatGptViewModel.uiState.collectAsStateWithLifecycle()
                    SettingsScreen(
                        viewModel = viewModel,
                        prefs = prefs,
                        notificationPermissionLauncher = notificationPermissionLauncher,
                        onNavigateToHabits = {
                            findNavController().navigate(R.id.action_settingsFragment_to_habitsListFragment)
                        },
                        onNavigateToSetup = {
                            findNavController().navigate(R.id.action_settingsFragment_to_setupFragment)
                        },
                        onNavigateToSpendSetup = {
                            findNavController().navigate(
                                R.id.action_settingsFragment_to_setupFragment,
                                bundleOf(SetupFragment.ARG_MODE to SetupFragment.MODE_SPEND),
                            )
                        },
                        onNavigateToChatGpt = {
                            ChatGptActivity.launch(requireContext())
                        },
                        onMeetYourBot = {
                            ChatGptActivity.launch(requireContext(), meetYourBot = true)
                        },
                        chatGptState = chatGptState,
                        onRefreshChatGpt = chatGptViewModel::refreshLocalSettings,
                        onSelectChatGptModel = chatGptViewModel::selectModel,
                        onSelectChatGptReasoning = chatGptViewModel::selectReasoning,
                        onSignOutChatGpt = chatGptViewModel::disconnect,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        chatGptViewModel.refreshLocalSettings()
    }

    override fun onDestroy() {
        // Ask MainActivity to run its seasonal-message check on the way back.
        // This used to go through a shared MainViewModel; now that settings has
        // its own activity (and so its own instance), the signal has to be an
        // explicit flag MainActivity reads on resume.
        Prefs(requireContext()).pendingMessageCheck = true
        super.onDestroy()
    }
}

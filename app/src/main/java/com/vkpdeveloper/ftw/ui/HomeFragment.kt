package com.vkpdeveloper.ftw.ui

import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.vkpdeveloper.ftw.assistant.AssistantConversation
import com.vkpdeveloper.ftw.assistant.AssistantHandoff
import kotlinx.coroutines.launch
import androidx.navigation.fragment.findNavController
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.chatgpt.ChatGptFragment
import com.vkpdeveloper.ftw.chatgpt.ChatGptViewModel
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsScreen
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.ui.compose.screens.HomeScreen
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

/**
 * Compose-based home fragment. Hosts the [HomeScreen] composable inside
 * a [ComposeView] and forwards navigation actions to the existing fragment
 * navigation graph.
 */
class HomeFragment : Fragment() {

    private val viewModel: MainViewModel by activityViewModels()
    private val chatGptViewModel: ChatGptViewModel by activityViewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            FtwTheme(darkTheme = true) {
                HomeScreen(
                    viewModel = viewModel,
                    onNavigateToAppDrawer = { flag, rename ->
                        showAppList(flag, rename)
                    },
                    onDoubleTapToLock = ::lockOnDoubleTapIfEnabled,
                    settings = { insets, showTour ->
                        SettingsScreen(
                            viewModel = viewModel,
                            chatGptViewModel = chatGptViewModel,
                            insets = insets,
                            onShowTour = showTour,
                            onOpenChat = { ChatGptFragment.open(findNavController()) },
                            onMeetYourBot = { ChatGptFragment.open(findNavController(), meetYourBot = true) },
                        )
                    },
                )
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                AssistantHandoff.pending.collect { handoff ->
                    if (handoff == AssistantHandoff.SAVED_CHAT) {
                        AssistantHandoff.consume(handoff)
                        val id = AssistantHandoff.chatId ?: return@collect
                        chatGptViewModel.loadChat(id)
                        ChatGptFragment.open(findNavController())
                        return@collect
                    }
                    if (handoff != AssistantHandoff.CHAT) return@collect
                    AssistantHandoff.consume(handoff)
                    val turns = AssistantConversation.today(requireContext()).messages
                    if (turns.isEmpty()) return@collect
                    chatGptViewModel.continueFromAssistant(turns)
                    ChatGptFragment.open(findNavController())
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Settings writes straight to Prefs; re-read whenever home comes back.
        viewModel.refreshHome(true)
        viewModel.isFtwDefault()
    }

    private fun lockOnDoubleTapIfEnabled() {
        val context = context ?: return
        if (!isResumed || !requireActivity().hasWindowFocus()) return
        if (findNavController().currentDestination?.id != R.id.mainFragment) return

        val enabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            isAccessServiceEnabled(context)
        } else {
            Prefs(context).lockModeOn
        }
        if (enabled) SystemCommandHelper.lockScreen(context)
    }

    private fun showAppList(flag: Int, rename: Boolean) {
        viewModel.getAppList()
        try {
            findNavController().navigate(
                R.id.action_mainFragment_to_appListFragment,
                bundleOf(
                    Constants.Key.FLAG to flag,
                    Constants.Key.RENAME to rename,
                ),
            )
        } catch (e: Exception) {
            findNavController().navigate(
                R.id.appListFragment,
                bundleOf(
                    Constants.Key.FLAG to flag,
                    Constants.Key.RENAME to rename,
                ),
            )
            e.printStackTrace()
        }
    }
}

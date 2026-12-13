package com.vkpdeveloper.ftw.chatgpt

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.navOptions
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.chatgpt.history.ChatTiming
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.ChatGptScreen
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.ChatHistoryScreen
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass

/**
 * The ChatGPT page. Lives inside MainActivity so the launcher stays a single
 * activity and usage trackers never see it as a separate app screen.
 *
 * [ChatGptViewModel] is activity scoped: sign-in runs a localhost callback
 * server in it, and pressing home mid sign-in pops this page. Keeping the
 * view model on the activity lets that sign-in finish anyway.
 */
class ChatGptFragment : Fragment() {

    private val viewModel: ChatGptViewModel by activityViewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Arguments describe how the page was opened; replaying them after a
        // configuration change would start yet another new chat.
        if (savedInstanceState == null) applyArguments()
    }

    private fun applyArguments() {
        val args = arguments ?: return
        val initialPrompt = args.getString(ARG_INITIAL_PROMPT)
        if (initialPrompt != null) viewModel.startNewChat(initialPrompt)
        else if (args.getBoolean(ARG_NEW_CHAT)) viewModel.startNewChat("")
        if (args.getBoolean(ARG_OPEN_HISTORY)) viewModel.openHistory()
        if (args.getBoolean(ARG_MEET_YOUR_BOT)) viewModel.requestMeetYourBot()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            FtwTheme {
                val state = viewModel.uiState.collectAsStateWithLifecycle().value
                val historyState = viewModel.historyState.collectAsStateWithLifecycle().value

                // The chat screens handle their own insets; this only paints
                // the page behind them. Glass leaves it clear for the wallpaper.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (isGlass) Modifier else Modifier.background(FtwTheme.colors.primaryInverse)),
                ) {
                    // History and a chat opened from it are two pages: back from the
                    // chat returns to the list, back from the list leaves this page.
                    val historyList = rememberLazyListState()
                    BackHandler(enabled = !historyState.visible && historyState.chatFromHistory) {
                        viewModel.backToHistory()
                    }
                    // History opened from a chat's title menu goes back to that chat.
                    BackHandler(enabled = historyState.visible && historyState.fromChat) {
                        viewModel.closeHistory()
                    }
                    AnimatedContent(
                        targetState = historyState.visible,
                        label = "chatPage",
                        transitionSpec = {
                            // Same page turn as Settings: into a chat slides in from the
                            // right, back to the list slides back.
                            val dir = if (targetState) -1 else 1
                            val slide = tween<IntOffset>(220)
                            val fade = tween<Float>(220)
                            (slideInHorizontally(slide) { dir * it / 6 } + fadeIn(fade)) togetherWith
                                (slideOutHorizontally(slide) { -dir * it / 6 } + fadeOut(fade))
                        },
                    ) { showHistory ->
                        val rowsShown = showHistory && historyState.items.isNotEmpty()
                        LaunchedEffect(rowsShown) {
                            withFrameNanos {}
                            when {
                                !showHistory -> ChatTiming.mark("chat", "chat page frame")
                                rowsShown -> ChatTiming.mark("history", "rows on screen (${historyState.items.size})")
                                else -> ChatTiming.mark("history", "first frame, no rows")
                            }
                        }
                        if (showHistory) {
                            ChatHistoryScreen(
                                state = historyState,
                                onBack = { requireActivity().onBackPressedDispatcher.onBackPressed() },
                                onQueryChange = viewModel::searchHistory,
                                onNewChat = viewModel::newChatFromHistory,
                                onSelectChat = viewModel::loadChat,
                                onRenameChat = viewModel::renameHistoryChat,
                                onDeleteChat = viewModel::deleteHistoryChat,
                                listState = historyList,
                            )
                        } else {
                            ChatGptScreen(
                                state = state,
                                onBack = { requireActivity().onBackPressedDispatcher.onBackPressed() },
                                onConnect = viewModel::connect,
                                onInputChange = viewModel::updateInput,
                                onSend = viewModel::sendMessage,
                                onCancel = viewModel::cancelResponse,
                                onApproveTool = viewModel::approvePendingTool,
                                onDenyTool = viewModel::denyPendingTool,
                                onNewChat = viewModel::newChat,
                                onKeepBotName = viewModel::keepCurrentBotName,
                                onSelectPersona = viewModel::selectMeetYourBotPersona,
                                onSkipMeetYourBotStep = viewModel::skipMeetYourBotStep,
                                onRetry = viewModel::retryLastMessage,
                                onRecheckBlocked = viewModel::recheckBlockedCapability,
                                onContinue = viewModel::continueAnswer,
                                onAnswerMemory = viewModel::answerMemorySuggestion,
                                onRenameChat = viewModel::renameChat,
                                onStarterSelected = viewModel::sendStarter,
                                onRegenerate = viewModel::regenerateLastAnswer,
                                onDeleteChat = viewModel::deleteCurrentChat,
                                onOpenHistory = viewModel::openHistoryFromChat,
                                onOpenChat = viewModel::loadChat,
                                onAddAttachments = viewModel::addAttachments,
                                onRemoveAttachment = viewModel::removeAttachment,
                                onCancelConnect = viewModel::cancelConnect,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        // Popped (back, home): the next open starts on the chat, not where this left off.
        if (isRemoving) viewModel.leaveChatPage()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshLocalSettings()
    }

    companion object {
        private const val ARG_NEW_CHAT = "new_chat"
        private const val ARG_OPEN_HISTORY = "open_history"
        private const val ARG_INITIAL_PROMPT = "initial_prompt"
        private const val ARG_MEET_YOUR_BOT = "meet_your_bot"

        /**
         * Opens the chat page. [backToHome] drops whatever is open (the search
         * page) so back from the chat lands on home instead.
         */
        fun open(
            navController: NavController,
            newChat: Boolean = false,
            openHistory: Boolean = false,
            initialPrompt: String? = null,
            meetYourBot: Boolean = false,
            backToHome: Boolean = false,
        ) {
            navController.navigate(
                R.id.chatGptFragment,
                bundleOf(
                    ARG_NEW_CHAT to newChat,
                    ARG_OPEN_HISTORY to openHistory,
                    ARG_INITIAL_PROMPT to initialPrompt,
                    ARG_MEET_YOUR_BOT to meetYourBot,
                ),
                navOptions {
                    launchSingleTop = true
                    if (backToHome) popUpTo(R.id.mainFragment)
                },
            )
        }
    }
}

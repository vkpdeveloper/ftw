package com.vkpdeveloper.ftw.chatgpt

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.WallpaperBlur
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.ChatGptScreen
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.ChatHistoryScreen
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

class ChatGptActivity : AppCompatActivity() {
    private val viewModel: ChatGptViewModel by viewModels()

    override fun attachBaseContext(context: Context) {
        val configuration = Configuration(context.resources.configuration).apply {
            fontScale = Prefs(context).textSizeScale
        }
        applyOverrideConfiguration(configuration)
        super.attachBaseContext(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(Prefs(this).appTheme)
        super.onCreate(savedInstanceState)

        applyLaunchIntent(intent)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WallpaperBlur.install(this)

        setContent {
            FtwTheme {
                val state = viewModel.uiState.collectAsStateWithLifecycle().value
                val historyState = viewModel.historyState.collectAsStateWithLifecycle().value

                if (historyState.visible) {
                    BackHandler { viewModel.closeHistory() }
                    ChatHistoryScreen(
                        state = historyState,
                        onQueryChange = viewModel::searchHistory,
                        onNewChat = viewModel::newChatFromHistory,
                        onSelectChat = viewModel::loadChat,
                        onLoadMore = viewModel::loadMoreHistory,
                    )
                } else {
                    ChatGptScreen(
                        state = state,
                        onConnect = viewModel::connect,
                        onConnectWithDeviceCode = viewModel::connectWithDeviceCode,
                        onInputChange = viewModel::updateInput,
                        onSend = viewModel::sendMessage,
                        onCancel = viewModel::cancelResponse,
                        onApproveTool = viewModel::approvePendingTool,
                        onDenyTool = viewModel::denyPendingTool,
                        onNewChat = viewModel::newChat,
                        onOpenVerificationLink = viewModel::openVerificationLink,
                        onKeepBotName = viewModel::keepCurrentBotName,
                        onSelectPersona = viewModel::selectMeetYourBotPersona,
                        onSkipMeetYourBotStep = viewModel::skipMeetYourBotStep,
                        onRetry = viewModel::retryLastMessage,
                        onRenameChat = viewModel::renameChat,
                        onStarterSelected = viewModel::sendStarter,
                    )
                }
            }
        }
    }

    /**
     * The activity is `singleTask` (so the launcher's HOME intent can't tear it
     * down mid sign-in), which means a re-launch arrives here instead of a fresh
     * onCreate — the extras have to be applied by hand or "new chat" and
     * "history" silently do nothing on the second launch.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLaunchIntent(intent)
    }

    private fun applyLaunchIntent(intent: Intent) {
        val initialPrompt = intent.getStringExtra(EXTRA_INITIAL_PROMPT)
        if (initialPrompt != null) viewModel.startNewChat(initialPrompt)
        else if (intent.getBooleanExtra(EXTRA_NEW_CHAT, false)) viewModel.newChatFromHistory()
        if (intent.getBooleanExtra(EXTRA_OPEN_HISTORY, false)) viewModel.openHistory()
        if (intent.getBooleanExtra(EXTRA_MEET_YOUR_BOT, false)) viewModel.requestMeetYourBot()
        // Consumed: a later resume of this same task must not replay them.
        intent.removeExtra(EXTRA_NEW_CHAT)
        intent.removeExtra(EXTRA_OPEN_HISTORY)
        intent.removeExtra(EXTRA_INITIAL_PROMPT)
        intent.removeExtra(EXTRA_MEET_YOUR_BOT)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshLocalSettings()
    }

    companion object {
        fun launch(
            context: Context,
            newChat: Boolean = false,
            openHistory: Boolean = false,
            initialPrompt: String? = null,
            meetYourBot: Boolean = false,
        ) {
            val options = ActivityOptions.makeCustomAnimation(context, 0, 0)
            val intent = Intent(context, ChatGptActivity::class.java)
                .putExtra(EXTRA_NEW_CHAT, newChat)
                .putExtra(EXTRA_OPEN_HISTORY, openHistory)
                .putExtra(EXTRA_INITIAL_PROMPT, initialPrompt)
                .putExtra(EXTRA_MEET_YOUR_BOT, meetYourBot)
            context.startActivity(intent, options.toBundle())
        }

        private const val EXTRA_NEW_CHAT = "new_chat"
        private const val EXTRA_OPEN_HISTORY = "open_history"
        private const val EXTRA_INITIAL_PROMPT = "initial_prompt"
        private const val EXTRA_MEET_YOUR_BOT = "meet_your_bot"
    }
}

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
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.data.Prefs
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
        super.onCreate(savedInstanceState)

        if (intent.getBooleanExtra(EXTRA_NEW_CHAT, false)) viewModel.newChat()
        if (intent.getBooleanExtra(EXTRA_OPEN_HISTORY, false)) viewModel.openHistory()

        WindowCompat.setDecorFitsSystemWindows(window, false)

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
                        onInputChange = viewModel::updateInput,
                        onSend = viewModel::sendMessage,
                        onCancel = viewModel::cancelResponse,
                        onApproveTool = viewModel::approvePendingTool,
                        onDenyTool = viewModel::denyPendingTool,
                        onOpenHistory = viewModel::openHistory,
                        onOpenVerificationLink = viewModel::openVerificationLink,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshLocalSettings()
    }

    companion object {
        fun launch(context: Context, newChat: Boolean = false, openHistory: Boolean = false) {
            val options = ActivityOptions.makeCustomAnimation(context, 0, 0)
            val intent = Intent(context, ChatGptActivity::class.java)
                .putExtra(EXTRA_NEW_CHAT, newChat)
                .putExtra(EXTRA_OPEN_HISTORY, openHistory)
            context.startActivity(intent, options.toBundle())
        }

        private const val EXTRA_NEW_CHAT = "new_chat"
        private const val EXTRA_OPEN_HISTORY = "open_history"
    }
}

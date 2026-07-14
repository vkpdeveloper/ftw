package com.vkpdeveloper.ftw.chatgpt

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.ChatGptScreen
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

        WindowCompat.setDecorFitsSystemWindows(window, false)

        setContent {
            FtwTheme {
                val state = viewModel.uiState.collectAsStateWithLifecycle().value
                ChatGptScreen(
                    state = state,
                    onConnect = viewModel::connect,
                    onInputChange = viewModel::updateInput,
                    onSend = viewModel::sendMessage,
                    onCancel = viewModel::cancelResponse,
                    onApproveTool = viewModel::approvePendingTool,
                    onDenyTool = viewModel::denyPendingTool,
                    onNewChat = viewModel::newChat,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshLocalSettings()
    }

    companion object {
        fun launch(context: Context, newChat: Boolean = false) {
            val options = ActivityOptions.makeCustomAnimation(context, 0, 0)
            val intent = Intent(context, ChatGptActivity::class.java)
                .putExtra(EXTRA_NEW_CHAT, newChat)
            context.startActivity(intent, options.toBundle())
        }

        private const val EXTRA_NEW_CHAT = "new_chat"
    }
}

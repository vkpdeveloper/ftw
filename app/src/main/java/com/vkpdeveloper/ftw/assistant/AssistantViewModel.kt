package com.vkpdeveloper.ftw.assistant

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthRepository
import com.vkpdeveloper.ftw.chatgpt.auth.CodexCredentialStore
import com.vkpdeveloper.ftw.chatgpt.network.CodexAuthenticatedClient
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponsesRepository
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolExecutor
import com.vkpdeveloper.ftw.data.Prefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient

internal data class AssistantState(
    val checkingAccount: Boolean = true,
    val connected: Boolean = false,
    val working: Boolean = false,
    val heard: String = "",
    val reply: AssistantReply? = null,
)

internal class AssistantViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = Prefs(application)
    private val client =
        OkHttpClient.Builder()
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .build()
    private val auth = CodexAuthRepository(CodexCredentialStore(application), client)
    private val responses = CodexResponsesRepository(CodexAuthenticatedClient(client, auth))
    private val tools = ChatGptToolExecutor(application) { available() }
    private val mutableState = MutableStateFlow(AssistantState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var session = newSession()
    var visible = false

    private fun available() = visible && AssistantOverlayService.enabled(getApplication())

    init {
        viewModelScope.launch {
            val connected = auth.currentAccount() != null
            mutableState.update { it.copy(checkingAccount = false, connected = connected) }
        }
    }

    private fun newSession() =
        AssistantSession(responses::stream) { name, args ->
            withContext(Dispatchers.Main.immediate) {
                check(available()) {
                    "Assistant closed."
                }
                // Only the explicit assistant commands may bypass chat's approval dialog.
                tools.execute(name, args, userApproved = name in AssistantSession.actionTools)
            }
        }

    fun submit(text: String) {
        if (!available() || state.value.working || text.isBlank() || !state.value.connected) return
        if (state.value.reply?.completedAction == true) session = newSession()
        mutableState.update { it.copy(working = true, heard = text, reply = null) }
        job = viewModelScope.launch {
            try {
                val reply =
                    withTimeout(65_000) {
                        session.respond(
                            text,
                            prefs.chatGptModel,
                            prefs.chatGptReasoningEffort,
                            SimpleDateFormat("yyyy-MM-dd EEEE HH:mm:ss Z", Locale.US)
                                .format(Date()) + " (${TimeZone.getDefault().id})",
                        )
                    }
                mutableState.update { it.copy(working = false, reply = reply) }
            } catch (_: TimeoutCancellationException) {
                session = newSession()
                mutableState.update {
                    it.copy(
                        working = false,
                        reply =
                            AssistantReply(
                                "Request timed out. Check Clock before trying an alarm or timer again."
                            ),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed connection is never automatically replayed, especially after a write.
                session = newSession()
                mutableState.update {
                    it.copy(
                        working = false,
                        reply = AssistantReply("Couldn't finish. Please try again."),
                    )
                }
            } finally {
                mutableState.update { it.copy(working = false) }
            }
        }
    }

    fun cancel() {
        job?.cancel()
        client.dispatcher.cancelAll()
        session = newSession()
        mutableState.update { it.copy(working = false) }
    }

    override fun onCleared() {
        cancel()
        client.connectionPool.evictAll()
        super.onCleared()
    }
}

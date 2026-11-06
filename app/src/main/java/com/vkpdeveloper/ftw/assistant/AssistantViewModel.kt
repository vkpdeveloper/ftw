package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.ai.AiBlock
import com.vkpdeveloper.ftw.ai.AiReceipts
import com.vkpdeveloper.ftw.ai.AiBlockedException
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthRepository
import com.vkpdeveloper.ftw.chatgpt.auth.CodexCredentialStore
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository
import com.vkpdeveloper.ftw.data.Prefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
    private val ai = com.vkpdeveloper.ftw.ai.AiClient(application, com.vkpdeveloper.ftw.ai.AiSurface.ASSISTANT)
    private val tools = AssistantTools(application) { available() }
    private val memories = MemoryRepository(application)
    private val mutableState = MutableStateFlow(AssistantState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private val conversation =
        AssistantConversation(
            read = { prefs.assistantConversation },
            write = { prefs.assistantConversation = it },
        )
    private var session = newSession()
    @Volatile var visible = false

    private fun available() = visible && AssistantOverlayService.enabled(getApplication())

    init {
        viewModelScope.launch {
            val connected = auth.currentAccount() != null
            mutableState.update { it.copy(checkingAccount = false, connected = connected) }
        }
    }

    private fun newSession() =
        AssistantSession(
            { ai.stream(it) },
            tools::confirm,
            tools::clearPending,
            memoryContext = memories::promptContext,
            conversation = conversation,
            execute = tools::execute,
        )

    suspend fun speechBias(): List<String> = tools.speechBias()

    fun confirm(id: String) {
        if (!available() || state.value.working) return
        runRequest { session.confirm(id) }
    }

    fun submit(text: String, alternatives: List<String> = emptyList()) {
        if (!available() || state.value.working || text.isBlank()) return
        if (state.value.reply?.completedAction == true) session = newSession()
        if (!session.hasPendingChoice) tools.prepare(alternatives)
        mutableState.update { it.copy(heard = text) }
        runRequest {
            session.respond(
                text,
                prefs.chatGptModel,
                prefs.chatGptReasoningEffort,
                SimpleDateFormat("yyyy-MM-dd EEEE HH:mm:ss Z", Locale.US).format(Date()) +
                    " (${TimeZone.getDefault().id})",
                aiAvailable = {
                    prefs.chatGptEnabled && (state.value.connected || auth.currentAccount() != null)
                },
            )
        }
    }

    private fun runRequest(request: suspend () -> AssistantReply) {
        mutableState.update { it.copy(working = true, reply = null) }
        job = viewModelScope.launch {
            try {
                val reply = withTimeout(65_000) { request() }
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
            } catch (blocked: AiBlockedException) {
                session = newSession()
                mutableState.update { it.copy(working = false, reply = AssistantReply(blockedLine(blocked.block))) }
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

    fun undo(receiptId: Long) {
        viewModelScope.launch {
            val done = AiReceipts.undo(getApplication(), receiptId)
            mutableState.update {
                it.copy(reply = AssistantReply(if (done) "Undone." else "Can't undo that now.", completedAction = true, failed = !done))
            }
        }
    }

    fun cancel() {
        tools.clearPending()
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

/** What the assistant says when AI can't run, with where to change it. */
internal fun blockedLine(block: AiBlock): String = when (block) {
    AiBlock.DAILY_LIMIT -> "${block.message} Raise it in Settings, AI, Usage."
    else -> block.message
}

package com.vkpdeveloper.ftw.assistant

import org.json.JSONObject
import com.vkpdeveloper.ftw.ai.AiBlock
import com.vkpdeveloper.ftw.ai.AiReceipts
import com.vkpdeveloper.ftw.ai.AiBlockedException
import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthRepository
import com.vkpdeveloper.ftw.chatgpt.auth.CodexCredentialStore
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository
import com.vkpdeveloper.ftw.chatgpt.network.CodexAuthenticatedClient
import com.vkpdeveloper.ftw.chatgpt.network.CodexModelsRepository
import com.vkpdeveloper.ftw.chatgpt.network.DemoChatStream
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
    /** What the pill shows while working: a tool's label, then the answer as it streams. */
    val progress: String = "",
    val heard: String = "",
    val reply: AssistantReply? = null,
    /** The failed request can be sent again: nothing was done on the phone. */
    val canRetry: Boolean = false,
)

internal class AssistantViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = Prefs(application)
    // Voice answers should be quick: give up on a dead network fast, not after a minute.
    private val client =
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    private val auth = CodexAuthRepository(CodexCredentialStore(application), client)
    private val authenticated = CodexAuthenticatedClient(client, auth)
    private val models =
        CodexModelsRepository(application, authenticated, CodexModelsRepository.CLIENT_VERSION)
    private val demo = DemoChatStream.isOn(application)
    private val ai = com.vkpdeveloper.ftw.ai.AiClient(application, com.vkpdeveloper.ftw.ai.AiSurface.ASSISTANT)
    private val tools = AssistantTools(application) { available() }
    private val memories = MemoryRepository(application)
    private val approvalText = com.vkpdeveloper.ftw.chatgpt.ToolApprovalText(application)
    private val mutableState = MutableStateFlow(AssistantState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var lastRequest = ""
    private val conversation = AssistantConversation.stored(application)
    private var session = newSession()
    @Volatile var visible = false

    private fun available() = visible && AssistantOverlayService.enabled(getApplication())

    init {
        viewModelScope.launch {
            val connected = demo || auth.currentAccount() != null ||
                com.vkpdeveloper.ftw.ai.AiRouter.readyKeyRoute(application, com.vkpdeveloper.ftw.ai.AiSurface.ASSISTANT.tier) != null
            mutableState.update { it.copy(checkingAccount = false, connected = connected) }
        }
    }

    private fun newSession() =
        AssistantSession(
            { ai.stream(it) },
            tools::confirm,
            tools::clearPending,
            memoryContext = {
                listOf(memories.promptContext(), com.vkpdeveloper.ftw.actions.ActionsSettings(getApplication()).config.writing.promptBlock())
                    .filter(String::isNotBlank).joinToString("\n\n")
            },
            conversation = conversation,
            execute = tools::execute,
            progress = { text -> mutableState.update { it.copy(progress = text) } },
            describe = { name, arguments ->
                approvalText.describe(name, arguments).let { text ->
                    listOfNotNull(text.action, text.detail?.lineSequence()?.firstOrNull()?.takeIf(String::isNotBlank)).joinToString(": ")
                }
            },
        )

    suspend fun speechHints(): AssistantTools.SpeechHints = tools.speechHints()

    fun confirm(id: String) {
        if (!available() || state.value.working) return
        runRequest { session.confirm(id) }
    }

    /** Do these: runs only the ticked steps of the plan on show (N63). */
    fun runPlan(ticked: Set<Int>) {
        if (!available() || state.value.working) return
        runRequest { session.runPlan(ticked) }
    }

    /** Undo on one done step; the other rows stay. */
    fun undoStep(receiptId: Long) {
        viewModelScope.launch {
            val undone = AiReceipts.undo(getApplication(), receiptId)
            mutableState.update { state ->
                state.copy(
                    reply = state.reply?.let { reply ->
                        reply.copy(done = reply.done.map { step ->
                            if (step.receiptId != receiptId) step
                            else step.copy(text = if (undone) "Undone: ${step.text}" else step.text, receiptId = null)
                        })
                    },
                )
            }
        }
    }

    fun retry() {
        if (state.value.canRetry) submit(lastRequest)
    }

    fun submit(text: String, alternatives: List<String> = emptyList()) {
        if (!available() || state.value.working || text.isBlank()) return
        if (state.value.reply?.completedAction == true) session = newSession()
        if (!session.hasPendingChoice) tools.prepare(alternatives)
        lastRequest = text
        mutableState.update { it.copy(heard = text) }
        runRequest {
            val (model, effort) = modelFor()
            session.respond(
                text,
                model,
                effort,
                // Minute precision: the model needs no seconds, and they'd change every ask.
                SimpleDateFormat("EEE d MMM yyyy HH:mm", Locale.US).format(Date()) +
                    " ${TimeZone.getDefault().id}",
                aiAvailable = {
                    demo ||
                        prefs.chatGptEnabled && (state.value.connected || auth.currentAccount() != null ||
                            com.vkpdeveloper.ftw.ai.AiRouter.readyKeyRoute(getApplication(), com.vkpdeveloper.ftw.ai.AiSurface.ASSISTANT.tier) != null)
                },
                online = ::online,
            )
        }
    }

    /** The fast model unless the user chose the chat's; see [AssistantModels.fast]. */
    private suspend fun modelFor(): Pair<String, String> =
        if (prefs.assistantModel == "chat") prefs.chatGptModel to prefs.chatGptReasoningEffort
        else AssistantModels.fast(models.cachedModels())

    private fun online(): Boolean {
        if (demo) return true
        val manager = getApplication<Application>().getSystemService(ConnectivityManager::class.java)
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun runRequest(request: suspend () -> AssistantReply) {
        mutableState.update { it.copy(working = true, reply = null, progress = "", canRetry = false) }
        job = viewModelScope.launch {
            try {
                val reply = withTimeout(20_000) { request() }
                mutableState.update { it.copy(working = false, reply = reply) }
            } catch (_: TimeoutCancellationException) {
                failed(timedOut = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (blocked: AiBlockedException) {
                session = newSession()
                mutableState.update { it.copy(working = false, reply = AssistantReply(blockedLine(blocked.block))) }
            } catch (_: Exception) {
                failed(timedOut = false)
            } finally {
                mutableState.update { it.copy(working = false, progress = "") }
            }
        }
    }

    /** A failed connection is never automatically replayed, especially after a write. */
    private fun failed(timedOut: Boolean) {
        val tool = session.lastTool
        session = newSession()
        val text =
            when {
                tool == "set_alarm" ->
                    "Request timed out. Check Clock before setting the alarm again."
                tool == "start_timer" ->
                    "Request timed out. Check Clock before starting the timer again."
                timedOut -> "That took too long. Try again."
                else -> "Couldn't finish. Try again."
            }
        // Only a request that did nothing on the phone is offered again.
        val retry = tool == null || tool !in AssistantSession.actionTools
        mutableState.update {
            it.copy(working = false, reply = AssistantReply(text, failed = true), canRetry = retry)
        }
    }

    /** "Remember" on a suggested fact: saved like an explicit request, with Undo. */
    fun remember(suggestion: com.vkpdeveloper.ftw.chatgpt.memory.MemorySuggestion) {
        viewModelScope.launch {
            val output = tools.execute("remember_memory", JSONObject(suggestion.rememberArguments()))
            val receipt = output.optJSONObject("receipt")
            mutableState.update {
                it.copy(
                    reply = AssistantReply(
                        if (output.optBoolean("ok")) "Saved to memory." else "Couldn't save that.",
                        completedAction = true,
                        failed = !output.optBoolean("ok"),
                        receiptId = receipt?.optLong("id")?.takeIf { receipt.optBoolean("undo") },
                    ),
                )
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
        mutableState.update { it.copy(working = false, progress = "") }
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

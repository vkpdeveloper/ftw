package com.vkpdeveloper.ftw.assistant

import org.json.JSONObject
import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vkpdeveloper.ftw.actions.ActionTools
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.analytics.Analytics
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthRepository
import com.vkpdeveloper.ftw.chatgpt.auth.CodexCredentialStore
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository
import com.vkpdeveloper.ftw.chatgpt.network.CodexAuthenticatedClient
import com.vkpdeveloper.ftw.chatgpt.network.CodexModelsRepository
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponsesRepository
import com.vkpdeveloper.ftw.chatgpt.network.DemoChatStream
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    /** What the pill shows while working: a tool's label, then the answer as it streams. */
    val progress: String = "",
    val heard: String = "",
    val reply: AssistantReply? = null,
    /** The failed request can be sent again: nothing was done on the phone. */
    val canRetry: Boolean = false,
)

internal class AssistantViewModel(application: Application) :
    AndroidViewModel(application), AssistantLoop.Brain {
    private val prefs = Prefs(application)
    // Voice answers should be quick: give up on a dead network fast, not after a minute.
    private val client =
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    private val auth = CodexAuthRepository(CodexCredentialStore(application), client)
    private val authenticated = CodexAuthenticatedClient(client, auth)
    private val responses = CodexResponsesRepository(authenticated)
    private val models =
        CodexModelsRepository(application, authenticated, CodexModelsRepository.CLIENT_VERSION)
    private val demo = DemoChatStream.isOn(application)
    private val tools = AssistantTools(application, announce = ::announce) { available() }
    private val memories = MemoryRepository(application)
    private val mutableState = MutableStateFlow(AssistantState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var lastRequest = ""
    private val conversation = AssistantConversation.stored(application)
    private var session = newSession()
    @Volatile var visible = false
    /**
     * Told about each reply once, as it arrives. State alone would not do: a
     * bar drawn again after a change of font or language would say it again.
     */
    var loop: AssistantLoop? = null
    /** For the request's ai_request event: tool names it ran, and whether it reached the model. */
    private val requestTools = java.util.concurrent.CopyOnWriteArraySet<String>()
    @Volatile private var requestUsedCloud = false

    private fun available() = visible && AiGate.isOn(getApplication())

    init {
        viewModelScope.launch {
            val connected = demo || auth.currentAccount() != null
            mutableState.update { it.copy(checkingAccount = false, connected = connected) }
        }
    }

    private fun newSession() =
        AssistantSession(
            { request ->
                requestUsedCloud = true
                if (demo) DemoChatStream.stream(request) else responses.stream(request)
            },
            tools::confirm,
            tools::clearPending,
            memoryContext = memories::promptContext,
            persona = { ChatGptPersona.fromPrefs(Prefs(getApplication())) },
            conversation = conversation,
            execute = { name, args ->
                requestTools += name
                tools.execute(name, args)
            },
            progress = { text -> mutableState.update { it.copy(progress = text) } },
            toolAllowed = { AiGate.toolAllowed(getApplication(), it) },
            ringing = tools::ringing,
        )

    suspend fun speechHints(): AssistantTools.SpeechHints = tools.speechHints()

    override val working get() = state.value.working
    override val reply get() = state.value.reply

    override fun confirm(id: String) {
        if (!available() || state.value.working) return
        runRequest(Analytics.AiInput.TYPED) { session.confirm(id) }
    }

    fun retry() {
        if (state.value.canRetry) submit(lastRequest)
    }

    /** After "Turn on": once the access is really on, the blocked request runs again (C04). */
    fun resumeBlocked() {
        val reply = state.value.reply ?: return
        val blocked = reply.blocked ?: return
        val call = reply.retry ?: return
        if (!available() || state.value.working) return
        if (!PermissionStatus.isGranted(getApplication(), prefs, blocked.capability)) return
        session = newSession()
        tools.prepare(emptyList())
        val text = lastRequest
        runRequest(Analytics.AiInput.TYPED) { session.resume(text, call) { ask(text) } }
    }

    override fun submit(text: String, alternatives: List<String>, voice: Boolean) {
        if (!available() || text.isBlank()) return
        if (working) cancel()
        if (state.value.reply?.completedAction == true) session = newSession()
        if (!session.hasPendingChoice) tools.prepare(alternatives)
        lastRequest = text
        mutableState.update { it.copy(heard = text) }
        runRequest(if (voice) Analytics.AiInput.VOICE else Analytics.AiInput.TYPED) { ask(text) }
    }

    private suspend fun ask(text: String): AssistantReply {
        val (model, effort) = modelFor()
        return session.respond(
            text,
            model,
            effort,
            // Minute precision: the model needs no seconds, and they'd change every ask.
            SimpleDateFormat("EEE d MMM yyyy HH:mm", Locale.US).format(Date()) +
                " ${TimeZone.getDefault().id}",
            aiAvailable = {
                demo ||
                    prefs.chatGptEnabled && (state.value.connected || auth.currentAccount() != null)
            },
            online = ::online,
            phoneOnly = { !AiGate.cloudAllowed(getApplication()) },
            screen = ScreenContext.latest.value?.let(ScreenContext::prompt),
        )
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

    private fun runRequest(input: Analytics.AiInput, request: suspend () -> AssistantReply) {
        mutableState.update { it.copy(working = true, reply = null, progress = "", canRetry = false) }
        requestTools.clear()
        requestUsedCloud = false
        val startedAt = System.currentTimeMillis()
        fun report(outcome: Analytics.AiOutcome) = Analytics.aiRequest(
            Analytics.AiSurface.ASSISTANT,
            input,
            if (requestUsedCloud) Analytics.AiRuntime.CLOUD else Analytics.AiRuntime.ON_DEVICE,
            outcome,
            requestTools.toList(),
            System.currentTimeMillis() - startedAt,
        )
        job = viewModelScope.launch {
            try {
                val reply = withTimeout(20_000) { request() }
                report(
                    when {
                        reply.link == AssistantLink.CONNECT -> Analytics.AiOutcome.SIGNED_OUT
                        reply.failed -> Analytics.AiOutcome.FAILED
                        else -> Analytics.AiOutcome.SUCCESS
                    }
                )
                show(reply)
            } catch (_: TimeoutCancellationException) {
                report(Analytics.AiOutcome.TIMEOUT)
                failed(timedOut = true)
            } catch (cancelled: CancellationException) {
                report(Analytics.AiOutcome.CANCELLED)
                throw cancelled
            } catch (_: Exception) {
                // Dropping a request also breaks its connection, which can surface first.
                currentCoroutineContext().ensureActive()
                report(Analytics.AiOutcome.FAILED)
                failed(timedOut = false)
            }
        }
    }

    private fun show(reply: AssistantReply, canRetry: Boolean = false) {
        mutableState.update { it.copy(working = false, progress = "", reply = reply, canRetry = canRetry) }
        // Another app is coming to the front, or music begins: the words would be cut off after one syllable.
        val leaving = reply.completedAction && !reply.failed && session.lastTool in leavingTools
        loop?.onReply(if (leaving) reply.copy(say = "") else reply)
    }

    /**
     * Shows and says [text] before the action it is about, like a call, and
     * returns once it has been heard. Dropped together with the request.
     */
    suspend fun announce(text: String) =
        withContext(Dispatchers.Main.immediate) {
            mutableState.update { it.copy(progress = text) }
            loop?.announce(text)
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
        show(AssistantReply(text, failed = true), canRetry = retry)
    }

    /** "Remember" on a suggested fact: saved like an explicit request. */
    fun remember(suggestion: com.vkpdeveloper.ftw.chatgpt.memory.MemorySuggestion) {
        viewModelScope.launch {
            val output = tools.execute("remember_memory", JSONObject(suggestion.rememberArguments()))
            mutableState.update {
                it.copy(
                    reply = AssistantReply(
                        if (output.optBoolean("ok")) "Saved to memory." else "Couldn't save that.",
                        completedAction = true,
                        failed = !output.optBoolean("ok"),
                    ),
                )
            }
        }
    }

    /** Drops the request being worked on: its reply is neither shown nor spoken. */
    override fun cancel() {
        tools.clearPending()
        job?.cancel()
        client.dispatcher.cancelAll()
        session = newSession()
        mutableState.update { it.copy(working = false, progress = "") }
    }

    /** Cancel on an action that has only been announced so far, see [AssistantLoop.callOff]. */
    fun callOff() {
        cancel()
        show(AssistantReply("Okay, cancelled.", closes = true))
    }

    override fun onCleared() {
        cancel()
        // Closing a TLS connection writes to the network, which kills the app on the main thread.
        client.dispatcher.executorService.execute { client.connectionPool.evictAll() }
        super.onCleared()
    }

    private companion object {
        val leavingTools =
            ActionTools.opening +
                setOf("open_app", "open_settings", "call_contact", "show_clock", "show_recent_calls", "control_media")
    }
}

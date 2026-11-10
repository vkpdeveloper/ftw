package com.vkpdeveloper.ftw.link

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.assistant.AssistantConversation
import com.vkpdeveloper.ftw.assistant.AssistantModels
import com.vkpdeveloper.ftw.assistant.AssistantReply
import com.vkpdeveloper.ftw.assistant.AssistantSession
import com.vkpdeveloper.ftw.assistant.AssistantTools
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
import com.vkpdeveloper.ftw.chatgpt.ChatGptSystemPrompt
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthRepository
import com.vkpdeveloper.ftw.chatgpt.auth.CodexCredentialStore
import com.vkpdeveloper.ftw.chatgpt.history.ChatHistoryRecord
import com.vkpdeveloper.ftw.chatgpt.history.ChatHistoryRepository
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository
import com.vkpdeveloper.ftw.chatgpt.network.CodexAuthenticatedClient
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexModelsRepository
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponsesRepository
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.chatgpt.network.CodexTranscriptWindow
import com.vkpdeveloper.ftw.chatgpt.network.DemoChatStream
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolCatalog
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolExecutor
import com.vkpdeveloper.ftw.ai.WebSearch
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * `assistant` and `chats`: the phone's assistant and chats, asked from a
 * computer. They run here with the phone's own login and tools; the computer
 * only sees text. A chat tool that needs a tap on the phone is answered with
 * "needs approval on the phone" so the model says so instead of acting.
 */
object LinkChats {
    private const val MAX_TOOL_ROUNDS = 8
    private const val TITLE_LENGTH = 60

    private lateinit var app: Context
    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }
    private val auth by lazy { CodexAuthRepository(CodexCredentialStore(app), client) }
    private val responses by lazy { CodexResponsesRepository(CodexAuthenticatedClient(client, auth)) }
    private val models by lazy {
        CodexModelsRepository(app, CodexAuthenticatedClient(client, auth), CodexModelsRepository.CLIENT_VERSION)
    }
    private val history by lazy { ChatHistoryRepository(app) }
    private val memories by lazy { MemoryRepository(app) }
    private val chatTools by lazy { ChatGptToolExecutor(app) }
    private val chatLocks = ConcurrentHashMap<String, Mutex>()
    /** One assistant talk per computer, like one per open bar on the phone. */
    private val assistants = ConcurrentHashMap<String, Pair<AssistantSession, AssistantTools>>()

    private fun init(context: Context) {
        if (!::app.isInitialized) app = context.applicationContext
    }

    private fun stream(request: CodexResponseRequest): Flow<CodexStreamEvent> =
        if (DemoChatStream.isOn(app)) DemoChatStream.stream(request) else responses.stream(request)

    private suspend fun requireAi() {
        if (!AiGate.cloudAllowed(app)) throw LinkError.unsupported("AI is off or set to this phone only")
        if (!DemoChatStream.isOn(app) && (!Prefs(app).chatGptEnabled || auth.currentAccount() == null)) {
            throw LinkError.denied("Connect your AI account on the phone")
        }
    }

    /** Runs [work] off the reader thread and replies with its result or error. */
    private fun answer(connection: LinkConnection, id: Int, work: suspend () -> JSONObject) {
        Link.scope.launch {
            try {
                connection.reply(id, work())
            } catch (e: LinkError) {
                connection.replyError(id, e)
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                connection.replyError(id, LinkError.failed("AI took too long"))
            } catch (e: Exception) {
                connection.replyError(id, LinkError.failed(e.message ?: "AI could not finish"))
            }
        }
    }

    /** Appends the new part of a growing text as `assistant.delta` events. */
    private class Deltas(private val connection: LinkConnection, private val re: Int) {
        private var sent = ""
        fun update(full: String) {
            if (!full.startsWith(sent) || full.length == sent.length) return
            connection.send(JSONObject().put("t", "assistant.delta").put("re", re).put("text", full.substring(sent.length)))
            sent = full
        }
    }

    // Assistant

    fun ask(context: Context, connection: LinkConnection, id: Int, message: JSONObject) {
        init(context)
        answer(connection, id) {
            requireAi()
            val fingerprint = connection.fingerprint
            // The session's progress goes to whichever request is running now.
            current[fingerprint] = Deltas(connection, id)
            val (session, tools) = assistants.getOrPut(fingerprint) {
                newAssistant { text -> if (text !in toolLabels) current[fingerprint]?.update(text) }
            }
            val choice = message.optString("choice").takeIf { it.isNotBlank() }
            val reply = withTimeout(60_000) {
                if (choice != null) {
                    session.confirm(choice)
                } else {
                    val text = message.optString("text").trim()
                    if (text.isEmpty()) throw LinkError.failed("Say something to ask")
                    if (!session.hasPendingChoice) tools.prepare(emptyList())
                    val (model, effort) = assistantModel()
                    session.respond(
                        text,
                        model,
                        effort,
                        SimpleDateFormat("EEE d MMM yyyy HH:mm", Locale.US).format(Date()) + " ${TimeZone.getDefault().id}",
                        phoneOnly = { !AiGate.cloudAllowed(app) },
                    )
                }
            }
            if (reply.completedAction) assistants.remove(connection.fingerprint)
            replyJson(reply)
        }
    }

    private val current = ConcurrentHashMap<String, Deltas>()
    /** What the phone's bar shows while a tool runs; not answer text. */
    private val toolLabels by lazy { (AssistantSession.allowedTools + "").map(AssistantSession::progressLabel).toSet() }

    private fun newAssistant(progress: (String) -> Unit): Pair<AssistantSession, AssistantTools> {
        val tools = AssistantTools(app) { AiGate.isOn(app) }
        val session = AssistantSession(
            ::stream,
            tools::confirm,
            tools::clearPending,
            memoryContext = memories::promptContext,
            conversation = AssistantConversation(),
            progress = progress,
            toolAllowed = { AiGate.toolAllowed(app, it) },
            execute = { name, args -> tools.execute(name, args) },
        )
        return session to tools
    }

    private suspend fun assistantModel(): Pair<String, String> {
        val prefs = Prefs(app)
        return if (prefs.assistantModel == "chat") prefs.chatGptModel to prefs.chatGptReasoningEffort
        else AssistantModels.fast(models.cachedModels())
    }

    private fun replyJson(reply: AssistantReply): JSONObject = JSONObject()
        .put("text", reply.text)
        .put("failed", reply.failed)
        .apply {
            if (reply.choices.isNotEmpty()) {
                put("choices", JSONArray().apply {
                    reply.choices.forEach { put(JSONObject().put("id", it.id).put("label", it.label).put("detail", it.detail)) }
                })
            }
            if (reply.sources.isNotEmpty()) put("sources", JSONArray(reply.sources))
        }

    fun onSessionEnded(fingerprint: String) {
        assistants.remove(fingerprint)
        current.remove(fingerprint)
    }

    // Chats

    fun list(context: Context, connection: LinkConnection, id: Int) {
        init(context)
        answer(connection, id) {
            val chats = JSONArray()
            history.refresh().forEach { meta ->
                chats.put(JSONObject().put("id", meta.id).put("title", meta.title.ifBlank { "New chat" }).put("updated", meta.updatedAt))
            }
            JSONObject().put("chats", chats)
        }
    }

    fun get(context: Context, connection: LinkConnection, id: Int, chatId: String) {
        init(context)
        answer(connection, id) {
            val record = history.load(chatId) ?: throw LinkError.notFound("That chat is gone")
            JSONObject().put("chatId", record.id).put("title", record.title).put("messages", messagesJson(record.messages))
        }
    }

    /** User and answer text only; persona bubbles of one answer join back into one message. */
    private fun messagesJson(messages: List<ChatGptMessageUi>): JSONArray {
        val out = JSONArray()
        var lastAnswerId: String? = null
        messages.forEach { message ->
            when (message.role) {
                ChatGptMessageUi.Role.USER -> {
                    lastAnswerId = null
                    out.put(JSONObject().put("role", "user").put("text", message.text).put("time", message.createdAt))
                }
                ChatGptMessageUi.Role.ASSISTANT -> {
                    if (message.text.isBlank()) return@forEach
                    val base = message.id.substringBefore(':')
                    if (base == lastAnswerId && out.length() > 0) {
                        val last = out.getJSONObject(out.length() - 1)
                        last.put("text", last.getString("text") + "\n\n" + message.text)
                    } else {
                        out.put(JSONObject().put("role", "assistant").put("text", message.text).put("time", message.createdAt))
                    }
                    lastAnswerId = base
                }
                else -> Unit
            }
        }
        return out
    }

    fun send(context: Context, connection: LinkConnection, id: Int, message: JSONObject) {
        init(context)
        answer(connection, id) {
            requireAi()
            val text = message.optString("text").trim()
            if (text.isEmpty()) throw LinkError.failed("Say something to send")
            val chatId = message.optString("chatId").takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            chatLocks.getOrPut(chatId) { Mutex() }.withLock {
                withTimeout(5 * 60_000) { runTurn(chatId, text, Deltas(connection, id)) }
            }
        }
    }

    /**
     * One chat turn, the way the phone's chat runs it: the chat's pinned model,
     * persona and prompt stamp, the chat id as the prompt cache key, tool rounds
     * until an answer, then the whole transcript saved to the chat's file.
     */
    private suspend fun runTurn(chatId: String, text: String, deltas: Deltas): JSONObject {
        val prefs = Prefs(app)
        val record = history.load(chatId)
        val now = System.currentTimeMillis()
        val persona = record?.persona?.normalized() ?: ChatGptPersona.fromPrefs(prefs)
        val memoryContext = memories.promptContext()
        val snapshot = ChatGptSystemPrompt.snapshot(
            app,
            record?.let { ChatGptSystemPrompt.restore(app, it.promptStampedAtMs, memoryContext, persona) },
            now,
            memoryContext,
            persona,
        )
        val model = record?.model?.takeIf { it.isNotBlank() } ?: prefs.chatGptModel
        val effort = record?.reasoningEffort?.takeIf { it.isNotBlank() } ?: prefs.chatGptReasoningEffort
        val transcript = record?.transcript.orEmpty().toMutableList()
        val messages = record?.messages.orEmpty().toMutableList()
        var windowStart = record?.transcriptWindowStart?.coerceIn(0, transcript.size) ?: 0

        transcript += CodexInputItem.Message("user", text)
        messages += ChatGptMessageUi(UUID.randomUUID().toString(), ChatGptMessageUi.Role.USER, text)
        val answer = StringBuilder()
        var round = 0
        while (true) {
            if (round++ >= MAX_TOOL_ROUNDS) throw LinkError.failed("AI used too many tool steps")
            val calls = mutableListOf<CodexStreamEvent.ToolCall>()
            val roundText = StringBuilder()
            windowStart = CodexTranscriptWindow.nextStart(transcript, windowStart)
            stream(
                CodexResponseRequest(
                    model = model,
                    instructions = snapshot.text,
                    input = CodexTranscriptWindow.apply(transcript, windowStart),
                    toolDefinitions = AiGate.filterTools(app, ChatGptToolCatalog.responsesApiDefinitions()).apply {
                        WebSearch.tool()?.let(::put)
                    },
                    reasoningEffort = effort,
                    promptCacheKey = chatId,
                ),
            ).collect { event ->
                when (event) {
                    is CodexStreamEvent.TextDelta -> {
                        roundText.append(event.text)
                        deltas.update(answer.toString() + roundText)
                    }
                    is CodexStreamEvent.OutputItem -> transcript += CodexInputItem.Raw(event.rawJson)
                    is CodexStreamEvent.ToolCall -> {
                        transcript += CodexInputItem.Raw(
                            JSONObject()
                                .put("type", "function_call")
                                .put("call_id", event.callId)
                                .put("name", event.name)
                                .put("arguments", event.arguments)
                                .toString(),
                        )
                        calls += event
                    }
                    is CodexStreamEvent.Failed -> throw LinkError.failed(event.message.ifBlank { "AI could not finish" })
                    is CodexStreamEvent.ReasoningDelta, is CodexStreamEvent.Completed -> Unit
                }
            }
            if (roundText.isNotBlank()) {
                messages += ChatGptMessageUi(UUID.randomUUID().toString(), ChatGptMessageUi.Role.ASSISTANT, roundText.toString().trim())
                if (answer.isNotEmpty()) answer.append("\n\n")
                answer.append(roundText.toString().trim())
            }
            if (calls.isEmpty()) break
            calls.forEach { call ->
                val spec = ChatGptToolCatalog.find(call.name)
                val args = runCatching { JSONObject(call.arguments) }.getOrNull()
                val output = if (spec?.requiresApprovalFor(args) == true) {
                    JSONObject()
                        .put("ok", false)
                        .put("error", JSONObject().put("code", "needs_phone").put("message", "This needs approval on the phone. Tell the user to ask for it there."))
                        .toString()
                } else {
                    chatTools.executeOutput(call.name, call.arguments)
                }
                transcript += CodexInputItem.ToolResult(call.callId, output)
                val ok = runCatching { JSONObject(output).optBoolean("ok") }.getOrDefault(false)
                messages += ChatGptMessageUi(
                    UUID.randomUUID().toString(),
                    ChatGptMessageUi.Role.TOOL,
                    "",
                    toolName = call.name,
                    toolStatus = if (ok) ChatGptMessageUi.ToolStatus.COMPLETE else ChatGptMessageUi.ToolStatus.FAILED,
                )
            }
        }
        val title = record?.title?.takeIf { it.isNotBlank() } ?: text.lineSequence().first().take(TITLE_LENGTH)
        history.save(
            ChatHistoryRecord(
                id = chatId,
                title = title,
                createdAt = record?.createdAt ?: now,
                updatedAt = System.currentTimeMillis(),
                model = model,
                reasoningEffort = effort,
                persona = persona,
                transcript = transcript,
                messages = messages,
                promptStampedAtMs = snapshot.renderedAtMs,
                transcriptWindowStart = windowStart,
            ),
        )
        return JSONObject().put("chatId", chatId).put("title", title).put("text", answer.toString())
    }
}

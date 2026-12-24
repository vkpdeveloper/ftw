package com.vkpdeveloper.ftw.link

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.assistant.AssistantChoice
import com.vkpdeveloper.ftw.assistant.AssistantConversation
import com.vkpdeveloper.ftw.assistant.AssistantModels
import com.vkpdeveloper.ftw.assistant.AssistantReply
import com.vkpdeveloper.ftw.assistant.AssistantSession
import com.vkpdeveloper.ftw.assistant.AssistantTools
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
import com.vkpdeveloper.ftw.chatgpt.ChatGptSystemPrompt
import com.vkpdeveloper.ftw.chatgpt.attachmentTitle
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachment
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachmentStore
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachments
import com.vkpdeveloper.ftw.chatgpt.firstLineTitle
import com.vkpdeveloper.ftw.chatgpt.splitPersonaBubbles
import com.vkpdeveloper.ftw.chatgpt.streamPersonaBubbles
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
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.StepText
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.thoughtStepTexts
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.toolStepText
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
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
    /** A bit over the store's own cap, so its "too big" message is the one people see. */
    private const val MAX_UPLOAD_BYTES = ChatAttachments.MAX_FILE_BYTES + 1024 * 1024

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
    private val attachmentStore by lazy { ChatAttachmentStore(app) }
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
                connection.replyError(id, LinkError.failed(readable(e.message)))
            }
        }
    }

    /** What the phone's chat would show for a failed request. */
    private fun readable(message: String?): String {
        val text = message?.takeIf(String::isNotBlank) ?: return "AI could not finish"
        return ChatAttachments.readableError(text) ?: text.take(180)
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
            // What the person asked, as the kept chat shows it: their words, or the label of the choice they picked.
            val asked = if (choice != null) barChoices[fingerprint]?.firstOrNull { it.id == choice }?.label.orEmpty() else message.optString("text").trim()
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
            barChoices[fingerprint] = reply.choices
            val chatId = keepBarTurn(fingerprint, asked, reply)
            if (reply.completedAction) {
                assistants.remove(fingerprint)
                barChats.remove(fingerprint)
            }
            replyJson(reply).apply { if (chatId != null) put("chatId", chatId) }
        }
    }

    /** The chat each computer's bar talk is kept as, so the computer can go on with it in Chats. */
    private val barChats = ConcurrentHashMap<String, String>()
    /** The choices the last bar answer offered, to keep a picked one by its label. */
    private val barChoices = ConcurrentHashMap<String, List<AssistantChoice>>()

    /**
     * Adds one bar question and its answer to the chat kept for this computer's
     * bar talk, and returns its id; null when nothing was kept (a failed answer,
     * or no folder for chat history).
     */
    private suspend fun keepBarTurn(fingerprint: String, asked: String, reply: AssistantReply): String? {
        if (asked.isBlank() || reply.text.isBlank() || reply.failed) return null
        val chatId = barChats.getOrPut(fingerprint) { UUID.randomUUID().toString() }
        return chatLocks.getOrPut(chatId) { Mutex() }.withLock {
            val prefs = Prefs(app)
            val record = barTurnRecord(
                history.load(chatId),
                chatId,
                asked,
                reply.kept,
                reply.sources,
                System.currentTimeMillis(),
                prefs.chatGptModel,
                prefs.chatGptReasoningEffort,
                ChatGptPersona.fromPrefs(prefs),
            )
            if (history.save(record)) chatId else null
        }
    }

    /**
     * [before] with one more bar turn: the question and answer as a chat turn,
     * so Chats on the phone or the computer goes on from it. A chat opened from
     * the bar keeps the chat model, and the title and model it already has.
     */
    internal fun barTurnRecord(
        before: ChatHistoryRecord?,
        chatId: String,
        asked: String,
        answer: String,
        sources: List<String>,
        now: Long,
        model: String,
        effort: String,
        persona: ChatGptPersona,
    ): ChatHistoryRecord = ChatHistoryRecord(
        id = chatId,
        title = before?.title?.takeIf { it.isNotBlank() } ?: firstLineTitle(asked) ?: "New chat",
        createdAt = before?.createdAt ?: now,
        updatedAt = now,
        model = before?.model?.takeIf { it.isNotBlank() } ?: model,
        reasoningEffort = before?.reasoningEffort?.takeIf { it.isNotBlank() } ?: effort,
        persona = before?.persona ?: persona,
        transcript = before?.transcript.orEmpty() + listOf(CodexInputItem.Message("user", asked), CodexInputItem.Message("assistant", answer)),
        messages = before?.messages.orEmpty() + listOf(
            ChatGptMessageUi(UUID.randomUUID().toString(), ChatGptMessageUi.Role.USER, asked, createdAt = now),
            ChatGptMessageUi(UUID.randomUUID().toString(), ChatGptMessageUi.Role.ASSISTANT, answer, sources = sources, createdAt = now),
        ),
        promptStampedAtMs = before?.promptStampedAtMs ?: 0,
        transcriptWindowStart = before?.transcriptWindowStart ?: 0,
    )

    private val current = ConcurrentHashMap<String, Deltas>()
    /** What the phone's bar shows while a tool runs; not answer text. */
    private val toolLabels by lazy { (AssistantSession.allowedTools + "").map(AssistantSession::progressLabel).toSet() }

    private fun newAssistant(progress: (String) -> Unit): Pair<AssistantSession, AssistantTools> {
        val tools = AssistantTools(app, onPhone = false) { AiGate.isOn(app) }
        val session = AssistantSession(
            ::stream,
            tools::confirm,
            tools::clearPending,
            memoryContext = memories::promptContext,
            persona = { ChatGptPersona.fromPrefs(Prefs(app)) },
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
        barChats.remove(fingerprint)
        barChoices.remove(fingerprint)
    }

    // Chats

    fun list(context: Context, connection: LinkConnection, id: Int, request: JSONObject) {
        init(context)
        answer(connection, id) {
            val chats = JSONArray()
            history.refresh().forEach { meta ->
                chats.put(JSONObject().put("id", meta.id).put("title", meta.title.ifBlank { "New chat" }).put("updated", meta.updatedAt))
            }
            // The bot's name, for "Message Ponshi" in the computer's composer.
            val data = JSONObject().put("chats", chats).put("bot", ChatGptPersona.fromPrefs(Prefs(app)).botName)
            LinkSame.reply(connection.remoteFeatures, "chats.list", request, data)
        }
    }

    fun get(context: Context, connection: LinkConnection, id: Int, chatId: String) {
        init(context)
        answer(connection, id) {
            val record = history.load(chatId) ?: throw LinkError.notFound("That chat is gone")
            JSONObject().put("chatId", record.id).put("title", record.title).put("messages", messagesJson(record.messages))
        }
    }

    /**
     * The chat as the phone shows it: user messages with their attachments,
     * one item per persona bubble, and thinking and tool steps in the words
     * the phone's step rows use.
     */
    internal fun messagesJson(messages: List<ChatGptMessageUi>): JSONArray {
        val out = JSONArray()
        messages.forEach { message ->
            when (message.role) {
                ChatGptMessageUi.Role.USER -> out.put(
                    JSONObject().put("role", "user").put("text", message.text).put("time", message.createdAt).apply {
                        if (message.attachments.isNotEmpty()) put("attachments", JSONArray(message.attachments.map(::attachmentJson)))
                    },
                )
                ChatGptMessageUi.Role.ASSISTANT -> {
                    if (message.text.isBlank()) return@forEach
                    out.put(
                        JSONObject().put("role", "assistant").put("text", message.text).put("time", message.createdAt).apply {
                            if (message.sources.isNotEmpty()) put("sources", JSONArray(message.sources))
                        },
                    )
                }
                ChatGptMessageUi.Role.THOUGHT -> thoughtStepTexts(message.text).forEach {
                    out.put(stepJson("thought", it, "done").put("time", message.createdAt))
                }
                ChatGptMessageUi.Role.TOOL -> {
                    // The phone shows an offer to remember under the answer, not as a step.
                    if (message.toolName == "suggest_memory") return@forEach
                    out.put(stepJson("tool", toolStepText(message), toolState(message.toolStatus)).put("time", message.createdAt))
                }
            }
        }
        return out
    }

    private fun attachmentJson(attachment: ChatAttachment) = JSONObject()
        .put("id", attachment.id)
        .put("kind", if (attachment.kind == ChatAttachment.Kind.IMAGE) "image" else "file")
        .put("name", attachment.name)
        .put("mime", attachment.mimeType)
        .put("size", attachment.sizeBytes)
        .apply { if (attachment.width > 0) put("w", attachment.width).put("h", attachment.height) }

    private fun stepJson(kind: String, text: StepText, state: String) = JSONObject()
        .put("role", "step")
        .put("kind", kind)
        .put("label", text.label)
        .put("state", state)
        .apply { text.detail?.let { put("detail", it) } }

    private fun toolState(status: ChatGptMessageUi.ToolStatus?) = when (status) {
        ChatGptMessageUi.ToolStatus.RUNNING, null -> "active"
        ChatGptMessageUi.ToolStatus.COMPLETE, ChatGptMessageUi.ToolStatus.APPROVED -> "done"
        else -> "failed"
    }

    /** A small JPEG of a photo sent in a chat; 400 px fits the 240 px tile on a sharp screen and stays under 64 KB. */
    fun thumb(context: Context, attachmentId: String): JSONObject {
        init(context)
        if (!ChatAttachments.isValidId(attachmentId) || !ChatAttachments.isImage(ChatAttachments.mimeForId(attachmentId))) {
            throw LinkError.notFound("That photo is gone")
        }
        val file = attachmentStore.file(attachmentId).takeIf(File::isFile) ?: throw LinkError.notFound("That photo is gone")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val sample = thumbSample(bounds.outWidth, bounds.outHeight, THUMB_EDGE)
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw LinkError.notFound("That photo is gone")
        return JSONObject().put("data", LinkMedia.encodeOwnedJpeg(bitmap, THUMB_EDGE, quality = 70))
    }

    private const val THUMB_EDGE = 400

    /** The biggest power of two that still leaves the long side at least [edge]; 4 when the size is unknown. */
    internal fun thumbSample(width: Int, height: Int, edge: Int): Int {
        val long = maxOf(width, height)
        if (long <= 0) return 4
        var sample = 1
        while (long / (sample * 2) >= edge) sample *= 2
        return sample
    }

    /** Replies with the stream id, then streams the photo or file as it was sent. */
    fun file(context: Context, connection: LinkConnection, requestId: Int, attachmentId: String) {
        init(context)
        val file = attachmentStore.file(attachmentId).takeIf { ChatAttachments.isValidId(attachmentId) && it.isFile }
            ?: throw LinkError.notFound("That file is gone")
        val stream = connection.newStreamId()
        connection.openStream(stream)
        // No name: attachments are stored by id, and the computer has the name from chats.get.
        connection.reply(
            requestId,
            JSONObject().put("stream", stream).put("size", file.length()).put("mime", ChatAttachments.mimeForId(attachmentId)),
        )
        Link.scope.launch(Dispatchers.IO) { connection.sendStream(stream, file.inputStream()) }
    }

    fun send(context: Context, connection: LinkConnection, id: Int, message: JSONObject) {
        init(context)
        // On the reader thread, so the sinks exist before the computer's chunks arrive.
        // A throw here would end the whole connection, so it becomes this request's error.
        val uploads = try {
            acceptUploads(connection, message.optJSONArray("attachments"))
        } catch (e: Exception) {
            connection.replyError(id, e as? LinkError ?: LinkError.failed("Couldn't take those files. Try again."))
            return
        }
        answer(connection, id) {
            try {
                requireAi()
                val text = message.optString("text").trim()
                if (text.isEmpty() && uploads.isEmpty()) throw LinkError.failed("Say something to send")
                val chatId = message.optString("chatId").takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
                chatLocks.getOrPut(chatId) { Mutex() }.withLock {
                    withTimeout(5 * 60_000) {
                        val attachments = importUploads(uploads)
                        runTurn(chatId, text, attachments, Turn(connection, id))
                    }
                }
            } finally {
                uploads.forEach { it.discard() }
            }
        }
    }

    /** One photo or file the computer streams with a chat message, kept in cache until imported. */
    private class Upload(val name: String, val mime: String, val file: File) {
        val done = CompletableDeferred<Boolean>()
        fun discard() {
            done.complete(false)
            file.delete()
        }
    }

    private fun acceptUploads(connection: LinkConnection, offers: JSONArray?): List<Upload> {
        if (offers == null) return emptyList()
        if (offers.length() > ChatAttachments.MAX_PER_MESSAGE) {
            throw LinkError.failed("Up to ${ChatAttachments.MAX_PER_MESSAGE} photos or files at a time")
        }
        val dir = File(app.cacheDir, "link_chat_uploads").apply { mkdirs() }
        return (0 until offers.length()).map { index ->
            val offer = offers.getJSONObject(index)
            val upload = Upload(
                offer.optString("name").substringAfterLast('/').substringAfterLast('\\').ifBlank { "File" }.take(120),
                offer.optString("mime"),
                File.createTempFile("upload", null, dir),
            )
            val output = upload.file.outputStream()
            val digest = MessageDigest.getInstance("SHA-256")
            var received = 0L
            connection.acceptStream(
                offer.optInt("stream"),
                object : LinkStreamSink {
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        received += length
                        if (received > MAX_UPLOAD_BYTES) return
                        digest.update(bytes, offset, length)
                        output.write(bytes, offset, length)
                    }

                    override fun end(sha256: String?) {
                        runCatching { output.close() }
                        val intact = sha256 == null || sha256.equals(LinkWire.hex(digest.digest()), ignoreCase = true)
                        upload.done.complete(intact && received <= MAX_UPLOAD_BYTES)
                    }

                    override fun cancel() {
                        runCatching { output.close() }
                        upload.done.complete(false)
                    }
                },
            )
            upload
        }
    }

    /** Waits for the uploads, then imports them the way the phone's own picker does. */
    private suspend fun importUploads(uploads: List<Upload>): List<ChatAttachment> {
        if (uploads.isEmpty()) return emptyList()
        val arrived = uploads.map { it.done }.awaitAll()
        return uploads.mapIndexed { index, upload ->
            if (!arrived[index]) throw LinkError.failed("${upload.name} didn't arrive. Try again.")
            when (val result = attachmentStore.import(Uri.fromFile(upload.file), upload.name, upload.mime.ifBlank { null })) {
                is ChatAttachmentStore.ImportResult.Imported -> result.attachment
                is ChatAttachmentStore.ImportResult.Rejected -> throw LinkError.failed(result.message)
            }
        }
    }

    /**
     * What a running turn tells the computer: answer text as `assistant.delta`
     * (with `bubble` on the first text of each persona bubble) and thinking
     * and tool steps as `chats.step`, keyed by `stepId`.
     */
    private class Turn(private val connection: LinkConnection, private val re: Int) {
        private var bubble = -1
        private var sent = ""
        private val steps = HashMap<String, String>()

        /** [roundText] is everything the model wrote this round, delimiters and all. */
        fun text(roundText: String) {
            val parts = streamPersonaBubbles(roundText)
            for (index in bubble.coerceAtLeast(0) until parts.size) {
                val starting = index != bubble
                if (starting) {
                    bubble = index
                    sent = ""
                }
                val part = parts[index]
                if (!part.startsWith(sent) || part.length == sent.length) continue
                connection.send(
                    JSONObject().put("t", "assistant.delta").put("re", re).put("text", part.substring(sent.length)).apply {
                        if (sent.isEmpty()) put("bubble", true)
                    },
                )
                sent = part
            }
        }

        /** A new round's text starts fresh bubbles after the steps between them. */
        fun endRound() {
            bubble = -1
            sent = ""
        }

        fun step(stepId: String, kind: String, text: StepText, state: String) {
            val json = stepJson(kind, text, state).apply { remove("role") }.put("stepId", stepId)
            val key = json.toString()
            if (steps.put(stepId, key) == key) return
            connection.send(json.put("t", "chats.step").put("re", re))
        }

        fun thoughts(round: Int, text: String, done: Boolean) {
            val parts = thoughtStepTexts(text)
            parts.forEachIndexed { index, part ->
                step("t$round.$index", "thought", part, if (done || index < parts.lastIndex) "done" else "active")
            }
        }
    }

    /** The send window with attachment references swapped for their bytes, as the phone's chat sends it. */
    internal suspend fun requestInput(context: Context, transcript: List<CodexInputItem>, windowStart: Int): List<CodexInputItem> {
        init(context)
        return attachmentStore.inline(CodexTranscriptWindow.apply(transcript, windowStart))
    }

    /**
     * One chat turn, the way the phone's chat runs it: the chat's pinned model,
     * persona and prompt stamp, the chat id as the prompt cache key, attachments
     * inlined for the request only, tool rounds until an answer, then the whole
     * transcript saved to the chat's file.
     */
    private suspend fun runTurn(chatId: String, text: String, attachments: List<ChatAttachment>, turn: Turn): JSONObject {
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

        transcript += CodexInputItem.Message("user", text, attachments)
        val turnStart = messages.size
        messages += ChatGptMessageUi(UUID.randomUUID().toString(), ChatGptMessageUi.Role.USER, text, attachments = attachments)
        val answer = StringBuilder()
        var round = 0
        while (true) {
            if (round++ >= MAX_TOOL_ROUNDS) throw LinkError.failed("AI used too many tool steps")
            val calls = mutableListOf<CodexStreamEvent.ToolCall>()
            val roundText = StringBuilder()
            val thought = StringBuilder()
            var thoughtAt = 0L
            windowStart = CodexTranscriptWindow.nextStart(transcript, windowStart)
            stream(
                CodexResponseRequest(
                    model = model,
                    instructions = snapshot.text,
                    input = requestInput(app, transcript, windowStart),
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
                        turn.text(roundText.toString())
                    }
                    is CodexStreamEvent.ReasoningDelta -> {
                        if (thought.isEmpty()) thoughtAt = System.currentTimeMillis()
                        thought.append(event.text)
                        turn.thoughts(round, thought.toString(), done = false)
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
                    is CodexStreamEvent.Failed -> throw LinkError.failed(readable(event.message))
                    is CodexStreamEvent.Completed -> Unit
                }
            }
            turn.endRound()
            if (thought.isNotBlank()) {
                turn.thoughts(round, thought.toString(), done = true)
                messages += ChatGptMessageUi(UUID.randomUUID().toString(), ChatGptMessageUi.Role.THOUGHT, thought.toString(), createdAt = thoughtAt)
            }
            val bubbles = splitPersonaBubbles(roundText.toString())
            if (bubbles.isNotEmpty()) {
                val base = UUID.randomUUID().toString()
                bubbles.forEachIndexed { index, bubble ->
                    messages += ChatGptMessageUi(if (index == 0) base else "$base:$index", ChatGptMessageUi.Role.ASSISTANT, bubble)
                }
                if (answer.isNotEmpty()) answer.append("\n\n")
                answer.append(bubbles.joinToString("\n\n"))
            }
            if (calls.isEmpty()) break
            calls.forEach { call ->
                val running = ChatGptMessageUi(
                    UUID.randomUUID().toString(),
                    ChatGptMessageUi.Role.TOOL,
                    "",
                    toolName = call.name,
                    toolStatus = ChatGptMessageUi.ToolStatus.RUNNING,
                )
                // The phone shows an offer to remember under the answer, not as a step.
                val shown = call.name != "suggest_memory"
                if (shown) turn.step(running.id, "tool", toolStepText(running), "active")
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
                val finished = running.copy(toolStatus = if (ok) ChatGptMessageUi.ToolStatus.COMPLETE else ChatGptMessageUi.ToolStatus.FAILED)
                if (shown) turn.step(finished.id, "tool", toolStepText(finished), toolState(finished.toolStatus))
                messages += finished
            }
        }
        val title = record?.title?.takeIf { it.isNotBlank() } ?: firstLineTitle(text) ?: attachmentTitle(attachments) ?: "New chat"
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
        return JSONObject()
            .put("chatId", chatId)
            .put("title", title)
            .put("text", answer.toString())
            .put("messages", messagesJson(messages.subList(turnStart, messages.size)))
    }
}

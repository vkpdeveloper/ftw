package com.vkpdeveloper.ftw.chatgpt

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch

import android.app.AppOpsManager
import android.app.Application
import android.os.Looper
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthException
import com.vkpdeveloper.ftw.chatgpt.history.ChatHistoryRepository
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolCatalog
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.isUserMessage
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.ChatRow
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.chatRows
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The chat's turn lifecycle against a scripted model: Stop, approvals, retry. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatGptViewModelTest {

    private val requests = mutableListOf<CodexResponseRequest>()
    private val summaryRequests = mutableListOf<CodexResponseRequest>()
    private val rounds = ArrayDeque<suspend FlowCollector<CodexStreamEvent>.() -> Unit>()
    private lateinit var viewModel: ChatGptViewModel

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Prefs(app).apply {
            chatGptEnabled = true
            chatGptPersonaOnboardingDone = true
        }
        viewModel = ChatGptViewModel(app, OkHttpClient()) { request ->
            // Titles are a side request of their own; they never take a scripted round.
            if (request.promptCacheKey?.startsWith("ftw-chat-title") == true) {
                return@ChatGptViewModel flow { emit(CodexStreamEvent.TextDelta("Title")); emit(completed()) }
            }
            if (request.promptCacheKey == "ftw-chat-earlier") {
                summaryRequests += request
                return@ChatGptViewModel flow { emit(CodexStreamEvent.TextDelta("Sister lives in Pune.\n")); emit(completed()) }
            }
            requests += request
            val round = rounds.removeFirst()
            flow { round() }
        }
        idle()
    }

    @Test
    fun `stop while a tool call is open leaves the next message valid`() {
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-1", "add_tasks", """{"tasks":["milk"],"date":null}"""))
            waitingOnHang = true
            awaitCancellation()
        }
        send("add milk, eggs and bread")
        viewModel.cancelResponse()
        idle()

        rounds += answer("Added milk.")
        send("just add milk")

        val input = requests.last().input
        assertTrue(ChatTranscript.unansweredCalls(input).isEmpty())
        assertEquals("cancelled", outputFor(input, "call-1").getJSONObject("error").getString("code"))
        assertEquals("Added milk.", viewModel.uiState.value.messages.last().text)
    }

    @Test
    fun `stopping a call shows it as stopped`() {
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-1", "start_timer", """{"seconds":1500,"label":null}"""))
            emit(completed())
        }
        send("add milk")
        assertNotNull(viewModel.uiState.value.pendingApproval)

        viewModel.cancelResponse()

        val state = viewModel.uiState.value
        assertNull(state.pendingApproval)
        assertEquals(ChatGptMessageUi.ToolStatus.STOPPED, state.messages.last().toolStatus)
    }

    @Test
    fun `a new message over an approval card denies it and goes through`() {
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-1", "set_deep_mode", """{"active":true,"description":null}"""))
            emit(CodexStreamEvent.ToolCall("call-2", "add_tasks", """{"tasks":["focus"],"date":null}"""))
            emit(completed())
        }
        send("start deep mode for 25 minutes")
        assertNotNull(viewModel.uiState.value.pendingApproval)

        rounds += answer("Okay.")
        send("actually make it 50 minutes")

        val input = requests.last().input
        assertEquals("user_denied", outputFor(input, "call-1").getJSONObject("error").getString("code"))
        assertEquals("skipped", outputFor(input, "call-2").getJSONObject("error").getString("code"))
        val messages = viewModel.uiState.value.messages
        assertTrue(messages.any { it.toolStatus == ChatGptMessageUi.ToolStatus.DENIED })
        assertEquals("actually make it 50 minutes", messages.last { it.role == ChatGptMessageUi.Role.USER }.text)
        assertNull(viewModel.uiState.value.pendingApproval)
    }

    @Test
    fun `retry after a failed tool round continues from that round`() {
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-1", "start_timer", """{"seconds":1500,"label":null}"""))
            emit(completed())
        }
        rounds += {
            emit(CodexStreamEvent.TextDelta("Half an ans"))
            emit(CodexStreamEvent.Failed("invalid_request_error", "Bad request"))
        }
        send("add pay rent")
        viewModel.denyPendingTool()
        settle()
        assertTrue(viewModel.uiState.value.canRetry)
        val failedInput = requests.last().input

        rounds += answer("Okay, nothing added.")
        viewModel.retryLastMessage()
        settle()

        assertEquals(3, requests.size)
        assertEquals(failedInput.size, requests.last().input.size)
        assertNull(viewModel.uiState.value.pendingApproval)
        val texts = viewModel.uiState.value.messages.map { it.text }
        assertFalse(texts.any { it.startsWith("Half an") })
        assertEquals("Okay, nothing added.", texts.last())
    }

    @Test
    fun `approval wait is recorded on the step`() {
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-1", "start_timer", """{"seconds":1500,"label":null}"""))
            emit(completed())
        }
        send("add milk")
        Thread.sleep(30)
        rounds += answer("Fine.")
        viewModel.denyPendingTool()
        settle()

        val step = viewModel.uiState.value.messages.first { it.toolStatus == ChatGptMessageUi.ToolStatus.DENIED }
        assertTrue(step.approvalWaitMs >= 30)
    }

    @Test
    fun `a denied step reads like the card it came from`() {
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-1", "start_timer", """{"seconds":1500,"label":null}"""))
            emit(completed())
        }
        send("25 minute timer")
        assertEquals("Start a 25 min timer", viewModel.uiState.value.pendingApproval?.text?.action)

        rounds += answer("Okay.")
        viewModel.denyPendingTool()
        settle()

        val step = viewModel.uiState.value.messages.first { it.toolStatus == ChatGptMessageUi.ToolStatus.DENIED }
        assertEquals("Start a 25 min timer", step.toolLabel)
    }

    @Test
    fun `a step blocked on usage access reruns its round once access is on`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val appOps = shadowOf(app.getSystemService(AppOpsManager::class.java))
        appOps.setMode("android:get_usage_stats", Process.myUid(), app.packageName, AppOpsManager.MODE_IGNORED)
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val screenTime = """{"start_date":"$today","end_date":"$today","limit":5}"""
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-1", "get_screen_time", screenTime))
            emit(completed())
        }
        rounds += answer("I need usage access for that.")
        send("how long was I on Instagram today?")
        assertEquals(PermissionStatus.Capability.USAGE_STATS, viewModel.uiState.value.blockedCapability?.capability)

        // Still off: nothing happens.
        viewModel.recheckBlockedCapability()
        assertEquals(2, requests.size)

        Thread.sleep(30) // The user is off in system settings.
        appOps.setMode("android:get_usage_stats", Process.myUid(), app.packageName, AppOpsManager.MODE_ALLOWED)
        rounds += answer("About an hour.")
        viewModel.recheckBlockedCapability()
        settle()

        assertEquals(3, requests.size)
        assertEquals(requests.first().input.size, requests.last().input.size)
        val state = viewModel.uiState.value
        assertNull(state.blockedCapability)
        assertFalse(state.messages.any { it.text == "I need usage access for that." })
        assertEquals("About an hour.", state.messages.last().text)
        // Time in settings is not thinking time.
        assertTrue(state.messages.single { it.toolLabel == "Usage access on" }.approvalWaitMs >= 30)
    }

    @Test
    fun `an answer cut short keeps its text and continues on request`() {
        rounds += {
            emit(CodexStreamEvent.TextDelta("Here is the first half"))
            emit(CodexStreamEvent.Completed(null, null, null, incompleteReason = "max_output_tokens"))
        }
        send("write me a long plan")
        val state = viewModel.uiState.value
        assertTrue(state.cutShort)
        assertNull(state.statusMessage)
        assertEquals("Here is the first half", state.messages.last().text)

        rounds += answer("and the second half.")
        viewModel.continueAnswer()
        settle()

        val messages = viewModel.uiState.value.messages
        assertFalse(viewModel.uiState.value.cutShort)
        assertEquals("continue", messages.last { it.role == ChatGptMessageUi.Role.USER }.text)
        assertEquals("and the second half.", messages.last().text)
    }

    @Test
    fun `a new default model reaches the open unpinned chat`() {
        val state = viewModel.uiState.value
        val other = state.availableModels.first { it.id != state.model }.id
        viewModel.selectDefaultModel(other)
        assertEquals(other, viewModel.uiState.value.model)

        rounds += answer("Hi.")
        send("hello")
        assertEquals(other, requests.last().model)
        assertEquals(other, Prefs(ApplicationProvider.getApplicationContext()).chatGptModel)
    }

    @Test
    fun `a suggested memory saves only on yes and is offered once per chat`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val memory = MemoryRepository(app)
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-1", "suggest_memory", suggestion("sister_city", "sister Priya lives in Pune")))
            emit(completed())
        }
        rounds += answer("Pune is lovely in winter.")
        send("my sister Priya lives in Pune, is it nice?")

        assertEquals("sister Priya lives in Pune", viewModel.uiState.value.memorySuggestion?.answer)
        assertTrue(runBlocking { memory.recall("sister", 5) }.isEmpty())
        // The offer is a line under the answer, never a step.
        assertTrue(chatRows(viewModel.uiState.value).none { it is ChatRow.Work })

        viewModel.answerMemorySuggestion(true)
        repeat(100) { if (runBlocking { memory.recall("sister", 5) }.isNotEmpty()) return@repeat; idle(); Thread.sleep(10) }
        assertEquals("sister Priya lives in Pune", runBlocking { memory.recall("sister", 5) }.single().answer)
        assertNull(viewModel.uiState.value.memorySuggestion)

        rounds += {
            emit(CodexStreamEvent.ToolCall("call-2", "suggest_memory", suggestion("dog_name", "dog is Bruno")))
            emit(completed())
        }
        rounds += answer("Hi Bruno.")
        send("my dog Bruno says hi")
        assertNull(viewModel.uiState.value.memorySuggestion)
    }

    @Test
    fun `lookups in one turn run together and answer in call order`() {
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-1", "recall_memories", """{"query":"diet","limit":5}"""))
            emit(CodexStreamEvent.ToolCall("call-2", "get_settings", "{}"))
            emit(CodexStreamEvent.ToolCall("call-3", "recall_memories", """{"query":"gym","limit":5}"""))
            emit(completed())
        }
        rounds += answer("Here you go.")
        send("what do you know about me and my settings?")

        assertTrue(requests.first().parallelToolCalls)
        val outputs = requests.last().input.filterIsInstance<CodexInputItem.ToolResult>()
        assertEquals(listOf("call-1", "call-2", "call-3"), outputs.map { it.callId })
        assertTrue(outputs.all { JSONObject(it.output).getBoolean("ok") })
        assertTrue(ChatTranscript.unansweredCalls(requests.last().input).isEmpty())
    }

    @Test
    fun `streamed words reach the screen once per frame, not per token`() {
        rounds += {
            "You have three tasks left today".split(" ").forEach { emit(CodexStreamEvent.TextDelta("$it ")) }
            waitingOnHang = true
            awaitCancellation()
        }
        val seen = mutableListOf<String>()
        val watch = viewModel.viewModelScope.launch {
            viewModel.uiState.collect { state ->
                state.messages.lastOrNull { it.role == ChatGptMessageUi.Role.ASSISTANT }?.text?.let(seen::add)
            }
        }
        send("what's left?")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))

        assertEquals("You have three tasks left today", seen.last().trim())
        assertTrue(seen.toString(), seen.distinct().size <= 2) // the empty start, then one frame
        watch.cancel()
        viewModel.cancelResponse()
        idle()
    }

    @Test
    fun `the next message clears a memory offer left unanswered`() {
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-1", "suggest_memory", suggestion("coffee", "likes oat milk flat whites")))
            emit(completed())
        }
        rounds += answer("Noted your order.")
        send("I always get an oat milk flat white")
        assertNotNull(viewModel.uiState.value.memorySuggestion)

        rounds += answer("Sure.")
        send("what time is it")
        assertNull(viewModel.uiState.value.memorySuggestion)
    }

    @Test
    fun `losing sign-in keeps the chat and it goes on after connecting`() {
        rounds += answer("Rent is due on the 5th.")
        send("when is rent due")
        rounds += { throw CodexAuthException("Session expired") }
        send("and the electricity bill?")

        val signedOut = viewModel.uiState.value
        assertEquals(ChatGptAccountState.SIGNED_OUT, signedOut.accountState)
        assertEquals(2, requests.size) // never retried
        assertEquals(
            listOf("when is rent due", "Rent is due on the 5th.", "and the electricity bill?"),
            signedOut.messages.map { it.text },
        )

        viewModel.connect()
        rounds += answer("The 12th.")
        send("electricity?")

        val input = requests.last().input.filterIsInstance<CodexInputItem.Message>().map { it.text }
        assertTrue(input.any { "when is rent due" in it })
        assertEquals("The 12th.", viewModel.uiState.value.messages.last().text)
    }

    @Test
    fun `a deleted chat comes back with undo`() {
        rounds += answer("Monday is gym.")
        send("plan my week")
        viewModel.openHistory()
        settleOn { viewModel.historyState.value.items.isNotEmpty() }
        val chat = viewModel.historyState.value.items.single()

        val host = FtwToast.Host(null)
        FtwToast.hosts += host
        try {
            viewModel.deleteHistoryChat(chat.id)
            settleOn { FtwToast.current.value?.action == "Undo" }
            assertTrue(viewModel.historyState.value.items.isEmpty())

            FtwToast.current.value!!.onAction()
            settleOn { viewModel.historyState.value.items.isNotEmpty() }
            assertEquals(chat.id, viewModel.historyState.value.items.single().id)
            val app = ApplicationProvider.getApplicationContext<Application>()
            assertNotNull(runBlocking { ChatHistoryRepository(app).load(chat.id) })
        } finally {
            FtwToast.hosts -= host
            FtwToast.dismiss()
        }
    }

    @Test
    fun `a first question from search is answered before meet your bot`() {
        Prefs(ApplicationProvider.getApplicationContext()).chatGptPersonaOnboardingDone = false
        rounds += answer("Carry an umbrella.")
        viewModel.startNewChat("will it rain today?")
        settle()

        assertNull(viewModel.uiState.value.meetYourBotStage)
        val asked = requests.single().input.filterIsInstance<CodexInputItem.Message>().map { it.text }
        assertTrue(asked.toString(), asked.any { "will it rain today?" in it })
        assertEquals("Carry an umbrella.", viewModel.uiState.value.messages.last().text)
    }

    @Test
    fun `a long chat keeps a pinned summary of what the window cut`() {
        // A real answer adds its output item, so each turn is two items.
        fun reply(text: String): suspend FlowCollector<CodexStreamEvent>.() -> Unit = {
            emit(CodexStreamEvent.TextDelta(text))
            emit(
                CodexStreamEvent.OutputItem(
                    """{"type":"message","role":"assistant","content":[{"type":"output_text","text":"$text"}]}""",
                ),
            )
            emit(completed())
        }
        send("my sister lives in Pune".also { rounds += reply("Nice.") })
        repeat(50) { send("next $it".also { rounds += reply("ok $it") }) }

        val cut = requests.last().input
        assertEquals("input ${cut.size}", 1, summaryRequests.size)
        val asked = (summaryRequests.single().input.single() as CodexInputItem.Message).text
        assertTrue(asked, "User: my sister lives in Pune" in asked)
        val pinned = cut.first() as CodexInputItem.Message
        assertEquals("developer", pinned.role)
        assertTrue(pinned.text, "- Sister lives in Pune." in pinned.text)
        assertTrue("window starts at a user turn after the pin", cut[1].isUserMessage())

        // Sticky: the next turn sends the same head, so the cache still hits.
        send("one more".also { rounds += reply("sure") })
        assertEquals(cut.take(5), requests.last().input.take(5))
        assertEquals(1, summaryRequests.size)
    }

    @Test
    fun `a private chat is never saved and leaves memory alone`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        runBlocking { MemoryRepository(app).remember("sister_city", "Where does my sister live?", "sister Priya lives in Pune") }
        rounds += answer("Try a quiet walk.")
        viewModel.startNewChat("how do I sleep better?", private = true)
        settle()

        assertTrue(viewModel.uiState.value.privateChat)
        val asked = requests.single()
        assertFalse("Pune" in asked.instructions)
        assertTrue("private chat" in asked.instructions)
        val tools = (0 until asked.toolDefinitions.length()).map { asked.toolDefinitions.getJSONObject(it).optString("name") }
        assertTrue(tools.isNotEmpty() && tools.none { it in ChatGptToolCatalog.MEMORY_TOOLS })
        viewModel.openHistory()
        idle()
        assertTrue(runBlocking { ChatHistoryRepository(app).loadPage(0, 10) }.items.isEmpty())

        // The next chat is an ordinary one again, with memory.
        rounds += answer("Pune it is.")
        viewModel.startNewChat("where does my sister live?")
        settle()
        assertFalse(viewModel.uiState.value.privateChat)
        assertTrue("Pune" in requests.last().instructions)
    }

    @Test
    fun `a chat opened from the list goes back to the list`() {
        rounds += answer("Monday is gym.")
        send("plan my week")
        viewModel.openHistory()
        settleOn { viewModel.historyState.value.items.isNotEmpty() }

        viewModel.loadChat(viewModel.historyState.value.items.single().id, fromList = true)
        settleOn { !viewModel.historyState.value.visible }
        assertTrue(viewModel.historyState.value.backToList)

        // Back from the list itself leaves the chat page as before.
        viewModel.openHistory()
        viewModel.closeHistory()
        assertFalse(viewModel.historyState.value.backToList)
        viewModel.startNewChat("")
        assertFalse(viewModel.historyState.value.backToList)
    }

    @Test
    fun `a follow-up from search carries on the recent chat`() {
        rounds += answer("Food was ₹9,200.")
        send("what did I spend on food?")
        viewModel.openHistory()
        settleOn { viewModel.historyState.value.items.isNotEmpty() }
        viewModel.newChat()

        val recent = runBlocking { viewModel.recentChat() }!!
        assertNull(runBlocking { viewModel.recentChat(nowMs = recent.updatedAt + 31 * 60_000L) })

        rounds += answer("Last month was ₹8,100.")
        viewModel.continueChat(recent.id, "and last month?")
        settleOn { viewModel.uiState.value.messages.lastOrNull()?.text == "Last month was ₹8,100." }

        // A resumed chat sends its saved turns as raw items.
        val sent = requests.last().input.joinToString("\n") {
            when (it) {
                is CodexInputItem.Message -> it.text
                is CodexInputItem.Raw -> it.json
                else -> ""
            }
        }
        assertTrue(sent, "what did I spend on food?" in sent)
        assertTrue(sent, "and last month?" in sent)
    }

    @Test
    fun `try again answers the last question afresh and edit takes it back`() {
        rounds += answer("Monday is gym.")
        send("plan my week")
        rounds += answer("Tuesday is gym.")
        viewModel.tryAgain()
        settleOn { viewModel.uiState.value.messages.lastOrNull()?.text == "Tuesday is gym." }

        val texts = viewModel.uiState.value.messages.map { it.text }
        assertEquals(listOf("plan my week", "Tuesday is gym."), texts)
        // The new round never sees the answer it replaces.
        val sent = requests.last().input.joinToString { (it as? CodexInputItem.Message)?.text.orEmpty() }
        assertFalse(sent, "Monday is gym." in sent)

        viewModel.editLastMessage()
        assertEquals("plan my week", viewModel.uiState.value.input)
        assertTrue(viewModel.uiState.value.messages.isEmpty())
    }

    @Test
    fun `edit works on a chat reopened from history`() {
        rounds += answer("Monday is gym.")
        send("plan my week")
        viewModel.openHistory()
        settleOn { viewModel.historyState.value.items.isNotEmpty() }
        viewModel.newChat()
        viewModel.loadChat(viewModel.historyState.value.items.single().id)
        settleOn { viewModel.uiState.value.messages.isNotEmpty() }

        // Saved turns come back as raw items, and still count as the question.
        viewModel.editLastMessage()
        assertEquals("plan my week", viewModel.uiState.value.input)
        assertTrue(viewModel.uiState.value.messages.isEmpty())
    }

    @Test
    fun `delete all chats clears history and the open chat`() {
        rounds += answer("Monday is gym.")
        send("plan my week")
        viewModel.openHistory()
        settleOn { viewModel.historyState.value.items.isNotEmpty() }
        assertEquals(1, runBlocking { viewModel.savedChatCount() })

        viewModel.deleteAllChats()
        settleOn { viewModel.uiState.value.messages.isEmpty() }

        assertEquals(0, runBlocking { viewModel.savedChatCount() })
        assertTrue(viewModel.historyState.value.items.isEmpty())
    }

    private fun settleOn(done: () -> Boolean) {
        repeat(300) {
            idle()
            if (done()) return
            Thread.sleep(10)
        }
        throw AssertionError("never settled")
    }

    private fun suggestion(key: String, answer: String) =
        JSONObject().put("key", key).put("question", "About $key?").put("answer", answer).toString()

    private fun send(text: String) {
        waitingOnHang = false
        viewModel.updateInput(text)
        viewModel.sendMessage()
        settle()
    }

    private fun answer(text: String): suspend FlowCollector<CodexStreamEvent>.() -> Unit = {
        emit(CodexStreamEvent.TextDelta(text))
        emit(completed())
    }

    private fun completed() = CodexStreamEvent.Completed(null, null, null)

    private fun outputFor(input: List<CodexInputItem>, callId: String): JSONObject =
        JSONObject(input.filterIsInstance<CodexInputItem.ToolResult>().single { it.callId == callId }.output)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /**
     * Rounds hop to IO for memory and the prompt, so the main looper alone
     * does not finish them: settle until the turn is waiting on the model
     * (still responding with a request made), the user (card) or nothing.
     */
    private fun settle() {
        repeat(300) {
            idle()
            val state = viewModel.uiState.value
            if (!state.isResponding || state.pendingApproval != null) return
            if (rounds.isEmpty() && requests.isNotEmpty() && waitingOnHang) return
            Thread.sleep(10)
        }
    }

    /** Set by a round that never finishes on its own, so settle() stops waiting on it. */
    private var waitingOnHang = false
}

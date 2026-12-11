package com.vkpdeveloper.ftw.chatgpt

import android.app.AppOpsManager
import android.app.Application
import android.net.Uri
import android.os.Looper
import android.util.Base64
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthException
import com.vkpdeveloper.ftw.chatgpt.history.ChatHistoryRepository
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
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
import java.io.File

/** The chat's turn lifecycle against a scripted model: Stop, approvals, retry. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatGptViewModelTest {

    private val requests = mutableListOf<CodexResponseRequest>()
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
    fun `stopping mid-stream keeps every word that already arrived`() {
        rounds += {
            listOf("Counting ", "slowly.").forEach { emit(CodexStreamEvent.ReasoningDelta(it)) }
            listOf("One ", "two ", "three ", "four.").forEach { emit(CodexStreamEvent.TextDelta(it)) }
            waitingOnHang = true
            awaitCancellation()
        }
        send("count to four")
        viewModel.cancelResponse()
        idle()

        val messages = viewModel.uiState.value.messages
        assertEquals("Counting slowly.", messages.single { it.role == ChatGptMessageUi.Role.THOUGHT }.text)
        assertEquals("One two three four.", messages.last().text)
    }

    @Test
    fun `stopping a call shows it as stopped`() {
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-1", "add_tasks", """{"tasks":["milk"],"date":null}"""))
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
            emit(CodexStreamEvent.ToolCall("call-1", "add_tasks", """{"tasks":["rent"],"date":null}"""))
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
            emit(CodexStreamEvent.ToolCall("call-1", "add_tasks", """{"tasks":["milk"],"date":null}"""))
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
    fun `asking again replaces the last answer and sends the same question`() {
        rounds += answer("First try.")
        send("name a red fruit")
        assertTrue(viewModel.uiState.value.canRegenerate)

        rounds += answer("Cherry.")
        viewModel.regenerateLastAnswer()
        settle()

        val messages = viewModel.uiState.value.messages
        assertEquals(listOf("name a red fruit", "Cherry."), messages.map { it.text })
        val input = requests.last().input.filterIsInstance<CodexInputItem.Message>()
        assertEquals("user", input.last().role)
        assertTrue(input.none { it.role == "assistant" })
    }

    @Test
    fun `a turn that ran a tool cannot be asked again`() {
        rounds += { emit(CodexStreamEvent.ToolCall("call-1", "add_tasks", """{"tasks":["milk"],"date":null}""")); emit(completed()) }
        rounds += answer("Added milk.")
        send("add milk")
        if (viewModel.uiState.value.pendingApproval != null) {
            viewModel.approvePendingTool()
            settle()
        }
        assertEquals("Added milk.", viewModel.uiState.value.messages.last().text)
        assertFalse(viewModel.uiState.value.canRegenerate)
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
        val app = ApplicationProvider.getApplicationContext<Application>()
        // Saves run in the background; history only lists the chat once one lands.
        settleOn { app.filesDir.walkTopDown().any { it.parentFile?.name == "ai" && "Monday is gym." in it.readText() } }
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
            assertNotNull(runBlocking { ChatHistoryRepository(app).load(chat.id) })
        } finally {
            FtwToast.hosts -= host
            FtwToast.dismiss()
        }
    }

    @Test
    fun `a chat from history opens at once, loads behind, and back returns to the list`() {
        rounds += answer("Monday is gym.")
        send("plan my week")
        val app = ApplicationProvider.getApplicationContext<Application>()
        // Saves run in the background; wait for the one with the answer.
        settleOn { app.filesDir.walkTopDown().any { it.parentFile?.name == "ai" && "Monday is gym." in it.readText() } }
        viewModel.openHistory()
        settleOn { viewModel.historyState.value.items.isNotEmpty() }
        val chat = viewModel.historyState.value.items.single()
        viewModel.newChat()

        // The title request runs in the background and can rename the chat after the list was read,
        // so the page's title is checked against the list as it stands when the chat opens.
        val title = viewModel.historyState.value.items.single { it.id == chat.id }.title
        viewModel.loadChat(chat.id)
        // Before any file is read the page has turned, titled, with a placeholder.
        assertFalse(viewModel.historyState.value.visible)
        assertTrue(viewModel.historyState.value.chatFromHistory)
        assertTrue(viewModel.uiState.value.loadingChat)
        assertEquals(title.takeIf(String::isNotBlank), viewModel.uiState.value.chatTitle)

        settleOn { !viewModel.uiState.value.loadingChat }
        assertEquals("Monday is gym.", viewModel.uiState.value.messages.last().text)

        viewModel.backToHistory()
        assertTrue(viewModel.historyState.value.visible)
        assertEquals(chat.id, viewModel.historyState.value.items.single().id)

        // Leaving the page from the list means the next open starts on the chat.
        viewModel.leaveChatPage()
        assertFalse(viewModel.historyState.value.visible)
        assertFalse(viewModel.historyState.value.chatFromHistory)
    }

    @Test
    fun `a step blocked on an access offers it and reruns that round once it is on`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val screenTime = """{"start_date":"2026-11-08","end_date":"2026-11-08","limit":5}"""
        fun usageAccess(mode: Int) = shadowOf(app.getSystemService(AppOpsManager::class.java))
            .setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName, mode)
        usageAccess(AppOpsManager.MODE_IGNORED)
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-1", "get_screen_time", screenTime))
            emit(completed())
        }
        rounds += answer("I need usage access for that.")
        send("screen time today")
        assertEquals(PermissionStatus.Capability.USAGE_STATS, viewModel.uiState.value.blockedCapability?.capability)

        // Still off: nothing reruns.
        viewModel.recheckBlockedCapability()
        settle()
        assertEquals(2, requests.size)

        usageAccess(AppOpsManager.MODE_ALLOWED)
        rounds += {
            emit(CodexStreamEvent.ToolCall("call-2", "get_screen_time", screenTime))
            emit(completed())
        }
        rounds += answer("About an hour today.")
        viewModel.recheckBlockedCapability()
        settle()

        assertEquals(4, requests.size)
        assertEquals(requests.first().input.size, requests[2].input.size)
        assertTrue(outputFor(requests.last().input, "call-2").getBoolean("ok"))
        val state = viewModel.uiState.value
        assertNull(state.blockedCapability)
        assertEquals("About an hour today.", state.messages.last().text)
        assertFalse(state.messages.any { it.text == "I need usage access for that." })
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

    @Test
    fun `a file goes out as data while the transcript keeps a reference`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val notes = File(app.cacheDir, "notes.txt").apply { writeText("The secret word is OTTER") }
        viewModel.addAttachments(listOf(Uri.fromFile(notes)))
        repeat(300) {
            idle()
            if (viewModel.uiState.value.pendingAttachments.all { it.attachment != null }) return@repeat
            Thread.sleep(10)
        }
        assertTrue(viewModel.uiState.value.canSendDraft)

        rounds += answer("OTTER.")
        send("what is the word?")
        rounds += answer("Sure.")
        send("thanks")

        val first = requests[0].input.last() as CodexInputItem.Raw
        val part = JSONObject(first.json).getJSONArray("content").getJSONObject(0)
        assertEquals("notes.txt", part.getString("filename"))
        val data = part.getString("file_data")
        assertTrue(data.startsWith("data:text/plain;base64,"))
        assertEquals("The secret word is OTTER", String(Base64.decode(data.substringAfter(","), Base64.DEFAULT)))
        // The next turn resends the same bytes, so the cached prefix holds.
        assertEquals(first.json, (requests[1].input.first() as CodexInputItem.Raw).json)
        val sent = viewModel.uiState.value.messages.first()
        assertEquals("notes.txt", sent.attachments.single().name)
        assertTrue(viewModel.uiState.value.pendingAttachments.isEmpty())
    }

    @Test
    fun `unsupported files are refused with a reason`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val archive = File(app.cacheDir, "photos.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        viewModel.addAttachments(listOf(Uri.fromFile(archive)))
        repeat(300) {
            idle()
            if (viewModel.uiState.value.attachmentNotice != null) return@repeat
            Thread.sleep(10)
        }
        assertTrue(viewModel.uiState.value.pendingAttachments.isEmpty())
        assertEquals("Can't attach photos.zip. Photos, PDFs and text files work.", viewModel.uiState.value.attachmentNotice)
    }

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

package com.vkpdeveloper.ftw.assistant

import android.app.Application
import android.provider.Settings
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h891dp-160dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantBarTest {
    @get:Rule
    val compose = createComposeRule()

    private var mode by mutableStateOf(BarMode.IDLE)
    private var pill by mutableStateOf("")
    private var typed by mutableStateOf("")
    private var card by mutableStateOf<BarCard?>(null)
    private var heard by mutableStateOf("")
    private var expanding by mutableStateOf(false)
    private val calls = mutableListOf<String>()
    private lateinit var view: View

    @Test
    fun micButtonSaysAndDoesWhatEachStateNeeds() {
        show()
        for ((state, label) in listOf(BarMode.IDLE to "Speak", BarMode.LISTENING to "Done talking", BarMode.SPEAKING to "Stop and speak", BarMode.TYPING to "Speak")) {
            become(state)
            compose.onNodeWithContentDescription(label).assertIsEnabled().performClick()
            assertEquals("$state", listOf("mic"), calls)
            calls.clear()
        }
        // Nothing to end or cut in on yet.
        become(BarMode.OPENING)
        compose.onNodeWithContentDescription("Opening the microphone").assertIsNotEnabled()
        become(BarMode.THINKING)
        compose.onNodeWithContentDescription("Speak").assertIsNotEnabled()
    }

    @Test
    fun typedWordsTurnTheMicIntoSend() {
        typed = "call mom"
        show(BarMode.TYPING)
        compose.onNodeWithContentDescription("Speak").assertDoesNotExist()
        compose.onNodeWithContentDescription("Send").performClick()
        assertEquals(listOf("send"), calls)
    }

    @Test
    fun pillOpensTypingWhileSpeakingAndListening() {
        show()
        for ((state, label) in listOf(BarMode.IDLE to "Ask CalmOS", BarMode.LISTENING to "Listening…", BarMode.SPEAKING to "Speaking…")) {
            become(state)
            compose.onNodeWithText(label).performClick()
            assertEquals("$state", listOf("type"), calls)
            calls.clear()
        }
    }

    @Test
    fun confirmationStaysAndWorksWhileTheMicIsOpen() {
        card = CONFIRM
        show(BarMode.LISTENING)
        compose.onNodeWithText("Say yes or no").assertIsDisplayed()
        compose.onNodeWithText("Do you want me to call Mom?").assertIsDisplayed()
        compose.onNodeWithContentDescription("Mobile ending 1234").assertIsDisplayed()
        // The words heard go in the pill; the question and its buttons stay.
        pill = "yes please"
        settle()
        compose.onNodeWithText("yes please").assertIsDisplayed()
        compose.onNodeWithText("Call").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("confirm mom", "reject"), calls)
    }

    /** Phone access is off: yes or no answers the dialer, and turning the access on is there too. */
    @Test
    @Config(qualifiers = "w320dp-h568dp-160dpi", fontScale = 2f)
    fun aQuestionWithAnActionOffersBothOnASmallPhoneToo() {
        card = needsAccess()
        show(BarMode.LISTENING)
        fun top(label: String) = compose.onNodeWithText(label).fetchSemanticsNode().also(::assertInside).positionInRoot.y
        assertTrue("apart from the answer's own buttons", top("Turn on") > top("Cancel") && top("Cancel") > top("Open dialer"))
        assertInside(compose.onNodeWithContentDescription("Done talking").fetchSemanticsNode())
        assertTrue("the question is squeezed out", compose.onNode(hasScrollAction()).fetchSemanticsNode().size.height >= 80)
        listOf("Turn on", "Open dialer", "Cancel").forEach { compose.onNodeWithText(it).performClick() }
        assertEquals(listOf("turn on", "confirm dial", "reject"), calls)
        // Also when the card says its first action leads.
        card = card?.copy(leads = true)
        settle()
        compose.onNodeWithText("Open dialer").assertIsDisplayed()
        compose.onNodeWithText("Turn on").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land-160dpi", fontScale = 2f)
    fun onALowScreenTheQuestionKeepsTheRoomAndTheActionScrolls() {
        card = needsAccess()
        show(BarMode.LISTENING)
        compose.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(view, bars(status = 32, navigation = 24)) }
        settle()
        assertTrue("the question is squeezed out", compose.onNode(hasScrollAction()).fetchSemanticsNode().size.height >= 60)
        listOf("Open dialer", "Cancel").forEach { assertInside(compose.onNodeWithText(it).fetchSemanticsNode()) }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Turn on").performScrollTo().performClick()
        assertEquals(listOf("turn on"), calls)
    }

    private fun needsAccess() = CONFIRM.copy(
        text = "I need phone access to call Mom for you. Do you want me to open the dialer instead?",
        choices = listOf(AssistantChoice("dial", "Open dialer", "mobile ··3210")),
        actions = listOf(CapsuleAction("Turn on") { calls += "turn on" }),
    )

    @Test
    fun everyTargetIsBigEnoughToHit() {
        val problem = BarCard("", "Didn't catch that.", true, emptyList(), listOf(CapsuleAction("Speak again") {}, CapsuleAction("Type instead") {}), false)
        val answer = BarCard("weather", "It's 24° in Pune.", true, emptyList(), listOf(CapsuleAction("imd.gov.in") {}), true)
        show()
        for (shown in listOf(CONFIRM, CONFIRM.copy(actions = problem.actions), WHICH_MOM, problem, answer)) {
            card = shown
            become(BarMode.IDLE)
            val targets = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
            assertTrue(targets.size > 3)
            targets.forEach { assertTrue("${it.config} is ${it.size}", it.size.height >= 48 && it.size.width >= 48) }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-160dpi", fontScale = 2f)
    fun aLongListOnASmallPhoneScrollsAndLeavesTheBarInPlace() {
        card = WHICH_MOM.copy(choices = (1..12).map { AssistantChoice("$it", "Mom number $it", "Mobile ··100$it") })
        show(BarMode.LISTENING)
        assertInside(compose.onNodeWithContentDescription("Done talking").fetchSemanticsNode())
        assertInside(compose.onNodeWithText("Say which one").fetchSemanticsNode())
        assertTrue(compose.onNodeWithText("call mom").fetchSemanticsNode().positionInRoot.y >= 0)
        // performScrollTo waits for the scroll to arrive, for ever if the clock stands still.
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Mom number 12").performScrollTo().performClick()
        compose.onNodeWithText("None of these").performScrollTo().performClick()
        assertEquals(listOf("confirm 12", "reject"), calls)
    }

    @Test
    fun theNewestWordsStayInSight() {
        show(BarMode.LISTENING)
        repeat(12) {
            pill += "and then remind me about errand number $it "
            settle()
        }
        val words = compose.onNodeWithText("errand number 11", substring = true, useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("the words must outgrow the pill for this to mean anything", words.size.height > words.boundsInRoot.height + 1)
        assertEquals(words.positionInRoot.y + words.size.height, words.boundsInRoot.bottom, 1f)
    }

    @Test
    fun onlyATapOffTheBarCloses() {
        card = BarCard("weather", "It's 24° in Pune.", true, emptyList(), emptyList(), false)
        show()
        val answer = compose.onNodeWithText("It's 24° in Pune.").assertHasNoClickAction()
        answer.performTouchInput { click() }
        // The card's empty edges are the card too.
        val edge = answer.fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput { click(Offset(edge.left - 10, edge.top - 40)) }
        compose.onRoot().performTouchInput { click(Offset(edge.right + 10, edge.bottom + 10)) }
        assertEquals(emptyList<String>(), calls)
        // A screen reader must not take the answer for a button that closes.
        val outside = compose.onNodeWithContentDescription("Outside the assistant").assertHasClickAction().fetchSemanticsNode()
        assertEquals("Close", outside.config.getOrNull(SemanticsActions.OnClick)?.label)
        assertNull(outside.config.getOrNull(SemanticsProperties.Text))
        compose.onRoot().performTouchInput { click(Offset(20f, 60f)) }
        assertEquals(listOf("close"), calls)
    }

    @Test
    fun theAnswerIsReadOutOnceNotOverTheVoice() {
        card = BarCard("weather", "It's 24° in Pune.", true, emptyList(), emptyList(), false)
        show()
        assertNotNull(liveRegion())
        become(BarMode.SPEAKING)
        assertNull(liveRegion())
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-160dpi")
    fun theKeyboardPushesTheBarUpAndAnAnswerWithNoRoomAway() {
        card = BarCard("weather", "It's 24° in Pune.", true, emptyList(), emptyList(), false)
        show(BarMode.TYPING)
        keyboard(260)
        compose.onNodeWithText("It's 24° in Pune.").assertIsDisplayed()
        assertTrue(compose.onNodeWithContentDescription("Speak").fetchSemanticsNode().boundsInRoot.bottom <= 568 - 260)
        keyboard(400)
        compose.onNodeWithText("It's 24° in Pune.").assertDoesNotExist()
        assertInside(compose.onNodeWithContentDescription("Speak").fetchSemanticsNode())
    }

    @Test
    fun theTopOfAnAnswerOpensTheChatAndAQuestionDoesNot() {
        card = BarCard("weather", "It's 24° in Pune.", true, emptyList(), emptyList(), canChat = true)
        show()
        compose.onNodeWithText("weather").performClick()
        assertEquals(listOf("expand"), calls)
        card = CONFIRM
        settle()
        compose.onNodeWithText("okay call mom").assertHasNoClickAction()
    }

    @Test
    fun aScrolledAnswerTurnsIntoTheChatWithoutItsWordsJumping() {
        showLongAnswer()
        val question = compose.onNodeWithText("tell me").fetchSemanticsNode().positionInRoot
        scrollPastTheEnd()
        assertEquals("only a finger pulls the card up", question, compose.onNodeWithText("tell me").fetchSemanticsNode().positionInRoot)
        compose.onNodeWithText("tell me").performClick()
        assertWordsStayWhileTheChatOpens()
    }

    @Test
    fun anAnswerPulledUpTurnsIntoTheChatFromWhereItWasLetGo() {
        showLongAnswer()
        scrollPastTheEnd()
        val resting = lastLine().single()
        val answer = compose.onNode(hasScrollAction())
        answer.performTouchInput { down(center) }
        repeat(8) {
            answer.performTouchInput { moveBy(Offset(0f, -40f), delayMillis = 100) }
            compose.waitForIdle()
        }
        assertTrue("the card follows the finger", lastLine().single() < resting - 30)
        answer.performTouchInput { advanceEventTime(300); up() }
        assertWordsStayWhileTheChatOpens()
    }

    private fun showLongAnswer() {
        card = BarCard("tell me", (1..40).joinToString("\n\n") { "Line number $it of the answer." }, true, emptyList(), emptyList(), canChat = true)
        show()
    }

    /** As TalkBack scrolls, and further than there is to scroll. */
    private fun scrollPastTheEnd() {
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
        settle()
    }

    private fun lastLine() =
        compose.onAllNodesWithText("Line number 40", substring = true, useUnmergedTree = true).fetchSemanticsNodes().map { it.positionInRoot.y }

    private fun assertWordsStayWhileTheChatOpens() {
        compose.waitForIdle()
        assertEquals(listOf("expand"), calls)
        val before = lastLine().single()
        expanding = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        assertEquals("the card fading out and the page growing from it", 2, lastLine().size)
        lastLine().forEach { assertEquals(before, it, 2f) }
    }

    /** With an endless animation the clock would never come to rest, and [settleFully] would time out. */
    @Test
    fun nothingMovesAtRest() {
        card = BarCard("weather", "It's 24° in Pune.", true, emptyList(), emptyList(), true)
        show()
        for (state in listOf(BarMode.IDLE, BarMode.OPENING, BarMode.LISTENING, BarMode.SPEAKING)) {
            mode = state
            settleFully()
        }
    }

    @Test
    fun withAnimationsRemovedNotEvenThinkingMoves() {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        show(BarMode.THINKING)
        settleFully()
        compose.onNodeWithText("Thinking…").assertIsDisplayed()
    }

    @Test
    fun theQuestionStaysInSightWhileThinking() {
        heard = "what's the weather like"
        show(BarMode.THINKING)
        compose.onNodeWithText("what's the weather like").assertIsDisplayed()
        compose.onNodeWithText("Thinking…").assertIsDisplayed()
        // A tool at work says so in the pill, not in a card that would jump when the answer comes.
        card = partial("Checking your calendar…")
        settle()
        compose.onNodeWithText("Checking your calendar…").assertIsDisplayed()
        compose.onNodeWithText("Thinking…").assertDoesNotExist()
    }

    @Test
    fun anAnswerWaitsUntilItsSizeIsKnown() {
        assertNull(cardShown(BarMode.THINKING, partial("It's 24°")))
        val long = partial("a".repeat(81))
        assertEquals(long, cardShown(BarMode.THINKING, long))
        // Finished answers and questions always show.
        val done = partial("It's 24°").copy(announce = true)
        assertEquals(done, cardShown(BarMode.THINKING, done))
        assertEquals(CONFIRM, cardShown(BarMode.LISTENING, CONFIRM))
        assertFalse(isShortAnswer("Eggs\nMilk"))
    }

    @Test
    fun thePillNamesTheState() {
        fun label(mode: BarMode, card: BarCard? = null, pill: String = "") = pillLabel(mode, pill, "Ask CalmOS", card)
        assertEquals("Say which one", label(BarMode.LISTENING, WHICH_MOM))
        assertEquals("Waiting for your answer", label(BarMode.IDLE, CONFIRM))
        assertEquals("Ask CalmOS", label(BarMode.IDLE, CONFIRM.copy(choices = emptyList())))
        // The first words of an answer are not a status, the ones of a tool are.
        assertEquals("Thinking…", label(BarMode.THINKING, partial("It's")))
        assertEquals("Answering…", label(BarMode.THINKING, partial("a".repeat(81))))
    }

    private fun partial(text: String) = BarCard("asked", text, announce = false, emptyList(), emptyList(), canChat = false)

    private fun liveRegion() =
        compose.onNodeWithText("It's 24° in Pune.", useUnmergedTree = true).fetchSemanticsNode().let { node ->
            generateSequence(node) { it.parent }.firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.LiveRegion) }
        }

    private fun assertInside(node: SemanticsNode) {
        val screen = compose.onRoot().fetchSemanticsNode().size
        val top = node.positionInRoot.y
        assertTrue("${node.config} at $top in $screen", top >= 0 && top + node.size.height <= screen.height)
        assertTrue("${node.config} is squashed to ${node.size}", node.size.height >= 48)
    }

    private fun keyboard(height: Int) {
        compose.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(view, bars(status = 24, keyboard = height)) }
        settle()
    }

    private fun bars(status: Int, navigation: Int = 0, keyboard: Int = 0) = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, status, 0, 0))
        .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navigation))
        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard))
        .build()

    private fun become(state: BarMode) {
        mode = state
        settle()
    }

    /** Thinking turns its star for as long as it thinks, so the clock is moved by hand. */
    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
    }

    private fun settleFully() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun show(state: BarMode = BarMode.IDLE) {
        mode = state
        compose.mainClock.autoAdvance = false
        compose.setContent {
            view = LocalView.current
            FtwTheme(darkTheme = true) {
                AssistantBar(
                    face = null,
                    shown = true,
                    mode = mode,
                    pillText = pill,
                    placeholder = "Ask CalmOS",
                    level = { 0.4f },
                    typed = typed,
                    card = card,
                    seeing = null,
                    expanding = expanding,
                    onAction = { calls += "send" },
                    onMic = { calls += "mic" },
                    onClose = { calls += "close" },
                    onTyping = { calls += "type" },
                    onTyped = { typed = it },
                    onConfirm = { calls += "confirm $it" },
                    onReject = { calls += "reject" },
                    onExpand = { calls += "expand" },
                    onExpanded = {},
                    heard = heard,
                )
            }
        }
        settle()
    }
}

private val CONFIRM = BarCard(
    "okay call mom", "Do you want me to call Mom?", announce = true,
    choices = listOf(AssistantChoice("mom", "Call", "Mobile ··1234")), actions = emptyList(), canChat = false,
)

private val WHICH_MOM = BarCard(
    "call mom", "Call which Mom?", announce = true,
    choices = listOf(AssistantChoice("a", "Mom", "Mobile ··1234"), AssistantChoice("b", "Mom Office", "Work ··9876")),
    actions = emptyList(), canChat = false,
)

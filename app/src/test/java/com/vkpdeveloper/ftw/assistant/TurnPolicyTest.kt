package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.assistant.TurnPolicy.next
import com.vkpdeveloper.ftw.chatgpt.BlockedCapabilityUi
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnPolicyTest {
    private val call = AssistantReply("Do you want me to call Mom?", choices = listOf(AssistantChoice("1", "Call", "")), question = true)
    private val needsCalls = BlockedCapabilityUi(PermissionStatus.Capability.CALL_PHONE, "Phone access", "To call for you.")
    private val done = AssistantReply("Timer set for 5 minutes.", completedAction = true, closes = true)

    @Test
    fun `a question asked aloud opens the microphone`() {
        assertEquals(NextTurn.LISTEN, next(call, aloud = true))
        assertEquals(NextTurn.LISTEN, next(AssistantReply("For how long?", question = true), aloud = true))
    }

    @Test
    fun `a typed request never opens the microphone`() {
        assertEquals(NextTurn.STAY, next(call, aloud = false))
    }

    @Test
    fun `an answer to read stays up`() {
        assertEquals(NextTurn.STAY, next(AssistantReply("Pune is lovely in winter."), aloud = true))
    }

    @Test
    fun `something done lets the bar go, spoken or typed`() {
        assertEquals(NextTurn.CLOSE, next(done, aloud = true))
        assertEquals(NextTurn.CLOSE, next(done, aloud = false))
    }

    @Test
    fun `nothing that still needs the user goes away by itself`() {
        assertEquals(NextTurn.STAY, next(done.copy(failed = true), aloud = true))
        assertEquals(NextTurn.STAY, next(done.copy(blocked = needsCalls), aloud = true))
        assertEquals(NextTurn.STAY, next(done.copy(link = AssistantLink.CONNECT), aloud = true))
        assertEquals(NextTurn.STAY, next(done.copy(sources = listOf("https://example.com")), aloud = true))
    }

    @Test
    fun `a missing access is only talked about when there is a question to answer`() {
        assertEquals(NextTurn.STAY, next(AssistantReply("I can't see your contacts.", blocked = needsCalls), aloud = true))
        val dialer = call.copy(text = "I can't call for you. Open the dialer instead?", blocked = needsCalls)
        assertEquals(NextTurn.LISTEN, next(dialer, aloud = true))
    }

    @Test
    fun `a question it gave up on is left to its buttons`() {
        assertEquals(NextTurn.STAY, next(call.copy(question = false), aloud = true))
        assertEquals(NextTurn.STAY, next(call.copy(question = false, closes = true), aloud = true))
    }

    @Test
    fun `a longer answer stays longer, within reason`() {
        assertEquals(1_800L, TurnPolicy.readMs("Done."))
        assertTrue(TurnPolicy.readMs("Timer set for five minutes from now") > TurnPolicy.readMs("Done."))
        assertEquals(12_000L, TurnPolicy.readMs("word ".repeat(500)))
    }
}

package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.chatgpt.network.DemoChatStream
import java.util.Calendar
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whole conversations, from the first words to the call that starts or doesn't. */
class AssistantTalkTest {
    /** A phone with a few contacts, which asks before every call like the real one. */
    private inner class Phone(vararg model: List<CodexStreamEvent>, var online: Boolean = true) {
        /** What really happened: "call Mom". */
        val done = mutableListOf<String>()
        val asked = mutableListOf<String>()
        var ringing = false
        val requests = mutableListOf<CodexResponseRequest>()
        private val rounds = model.toMutableList()
        private var pending = emptyMap<String, () -> JSONObject>()
        val session =
            AssistantSession(
                { request ->
                    requests += request
                    check(rounds.isNotEmpty()) { "AI was not expected here" }
                    (rounds.removeAt(0) + CodexStreamEvent.Completed("test", 1, 1)).asFlow()
                },
                confirmAction = { id -> pending.getValue(id)().also { pending = emptyMap() } },
                clearPending = { pending = emptyMap() },
                now = { Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 24, 16, 32, 0) }.time },
                ringing = { ringing },
            ) { name, args ->
                asked += "$name ${args.optString("query")}".trim()
                if (name == "call_contact") call(args.getString("query")) else success("Done: $name.").also { done += name }
            }

        private fun call(query: String): JSONObject {
            fun calling(name: String): () -> JSONObject = { success("Okay, calling $name.").also { done += "call $name" } }
            return when (query) {
                "mom", "dad" -> {
                    val name = query.replaceFirstChar(Char::uppercase)
                    ask("Do you want me to call $name?", Triple("Call", "mobile ··3210", calling(name)))
                }
                "rahul" ->
                    ask(
                        "Which Rahul should I call, Rahul Sharma or Rahul Verma?",
                        Triple("Rahul Sharma", "mobile ··4321", calling("Rahul Sharma")),
                        Triple("Rahul Verma", "work ··8800", calling("Rahul Verma")),
                    )
                "priya" ->
                    ask(
                        "I found 6 people for Priya. Which one should I call?",
                        Triple("Priya", "mobile ··4321", calling("Priya")),
                        Triple("Priya", "work ··8800", calling("Priya")),
                    )
                else ->
                    JSONObject().put("ok", false)
                        .put("error", JSONObject().put("code", "contact_not_found").put("message", "I can't find $query in your contacts."))
            }
        }

        private fun ask(question: String, vararg options: Triple<String, String, () -> JSONObject>): JSONObject {
            pending = options.mapIndexed { i, option -> "id-$i" to option.third }.toMap()
            val choices = JSONArray(options.mapIndexed { i, (label, detail) -> JSONObject().put("id", "id-$i").put("label", label).put("detail", detail) })
            return JSONObject().put("ok", true).put("data", JSONObject().put("confirmation", true).put("message", question).put("choices", choices))
        }

        fun say(text: String) = runBlocking { session.respond(text, "model", "low", "now", online = { online }) }

        fun lastSaid() = requests.last().input.filterIsInstance<CodexInputItem.Message>().last { it.role == "user" }.text.substringBefore("\n\nNow:")
    }

    private fun success(message: String) = JSONObject().put("ok", true).put("data", JSONObject().put("message", message))

    private fun text(text: String) = listOf(CodexStreamEvent.TextDelta(text))

    private fun tool(name: String, arguments: String) = CodexStreamEvent.ToolCall("call-$name", name, arguments)

    private fun question(text: String) = listOf(tool(AssistantSession.ASK_USER, JSONObject().put("question", text).toString()))

    @Test
    fun `okay call mom, yes`() {
        val phone = Phone()
        val question = phone.say("okay call mom")
        assertEquals("Do you want me to call Mom?", question.spoken)
        assertTrue(question.asks)
        assertFalse(question.closes)
        assertTrue(phone.done.isEmpty())
        val done = phone.say("yes")
        assertEquals("Okay, calling Mom.", done.spoken)
        assertTrue(done.completedAction && done.closes)
        assertFalse(done.asks)
        assertEquals(listOf("call Mom"), phone.done)
        assertTrue(phone.requests.isEmpty())
    }

    @Test
    fun `no ends it and nothing is called`() {
        val phone = Phone()
        phone.say("call mom")
        val reply = phone.say("no thanks")
        assertEquals("Okay, cancelled.", reply.spoken)
        assertTrue(reply.closes)
        assertFalse(phone.session.hasPendingChoice)
        assertTrue(phone.done.isEmpty())
    }

    @Test
    fun `three answers it can't make out leave the buttons and close the microphone`() {
        val phone = Phone()
        phone.say("call mom")
        val first = phone.say("banana")
        assertEquals("Sorry, I didn't get that. Do you want me to call Mom?", first.spoken)
        assertTrue(first.asks)
        val second = phone.say("maybe")
        // The apology doesn't pile up.
        assertEquals("Sorry, I didn't get that. Do you want me to call Mom?", second.text)
        assertTrue(second.asks)
        val third = phone.say("purple")
        assertFalse(third.asks)
        assertFalse(third.closes)
        assertEquals("Sorry, I couldn't make that out. You can tap your answer instead.", third.spoken)
        assertEquals(1, third.choices.size)
        assertTrue(phone.done.isEmpty())
        // Its button still works.
        runBlocking { phone.session.confirm(third.choices.single().id) }
        assertEquals(listOf("call Mom"), phone.done)
    }

    @Test
    fun `yes to several people asks which one`() {
        val phone = Phone()
        assertEquals("Which Rahul should I call, Rahul Sharma or Rahul Verma?", phone.say("call Rahul").spoken)
        val reply = phone.say("yes")
        assertEquals("Sorry, which one? Rahul Sharma or Rahul Verma?", reply.spoken)
        assertTrue(reply.asks)
        assertTrue(phone.done.isEmpty())
        phone.say("the second one")
        assertEquals(listOf("call Rahul Verma"), phone.done)
    }

    @Test
    fun `a name that was only nearly right is asked about before the call`() {
        val phone = Phone()
        phone.say("call Rahul")
        val sure = phone.say("Vermaa")
        assertEquals("Do you mean Rahul Verma?", sure.spoken)
        assertEquals(listOf("Rahul Verma"), sure.choices.map { it.label })
        assertTrue(sure.asks && phone.done.isEmpty())
        assertEquals("Okay, calling Rahul Verma.", phone.say("yes").spoken)

        val other = Phone()
        other.say("call Rahul")
        other.say("Vermaa")
        other.say("no")
        assertTrue(other.done.isEmpty())
    }

    @Test
    fun `AI never gets the names that were only offered`() {
        val phone = Phone(text("Paris."))
        phone.say("call Rahul")
        phone.say("never mind")
        phone.say("What is the capital of France")
        val sent = phone.requests.single().input.joinToString()
        assertTrue(sent, "call Rahul" in sent && "Sharma" !in sent && "Verma" !in sent && "4321" !in sent)
    }

    @Test
    fun `nor do they after contacts were turned on for it`() {
        val phone = Phone(text("Sunny."))
        val call = AssistantCommand("call_contact", JSONObject().put("query", "rahul"))
        val reply = runBlocking { phone.session.resume("call Rahul", call) { error("It runs again as it was") } }
        assertEquals("Which Rahul should I call, Rahul Sharma or Rahul Verma?", reply.text)
        phone.say("what's the weather like in Paris")
        val sent = phone.requests.single().input.toString()
        assertTrue(sent, "call Rahul" in sent && "Sharma" !in sent && "Verma" !in sent)
    }

    @Test
    fun `skip it in a fresh bar is about the music`() {
        val phone = Phone(text("Nothing is playing."))
        assertFalse(phone.say("skip it").text == "Okay.")
    }

    @Test
    fun `stop while an alarm rings needs no AI`() {
        listOf("stop it", "cancel", "cancel it", "alarm band karo").forEach { said ->
            val phone = Phone(online = false)
            phone.ringing = true
            phone.say(said)
            assertEquals(said, listOf("turn_off_alarm"), phone.done)
        }
    }

    @Test
    fun `people with one name are told apart by their numbers, never read out whole`() {
        val phone = Phone()
        assertEquals("I found 6 people for Priya. Which one should I call? Mobile or work?", phone.say("call Priya").spoken)
        phone.say("the one ending 8800")
        assertEquals(1, phone.done.size)
    }

    @Test
    fun `a new count of tries starts with every question`() {
        val phone = Phone()
        phone.say("call mom")
        phone.say("banana")
        phone.say("banana")
        phone.say("no, call Dad")
        assertTrue(phone.say("banana").asks)
        assertTrue(phone.say("banana").asks)
        phone.say("yes")
        assertEquals(listOf("call Dad"), phone.done)
    }

    @Test
    fun `corrections go to the new person, still with a question first`() {
        listOf("no, call Dad", "no, Dad", "actually call Dad instead", "I meant Dad", "wait, call Dad").forEach { said ->
            val phone = Phone()
            phone.say("call mom")
            assertEquals(said, "Do you want me to call Dad?", phone.say(said).spoken)
            assertTrue(said, phone.done.isEmpty())
            phone.say("yeah")
            assertEquals(said, listOf("call Dad"), phone.done)
        }
    }

    @Test
    fun `a correction the phone can't place goes to AI in the user's words, or cancels without it`() {
        val phone = Phone(text("Okay, I'll leave it."))
        phone.say("call mom")
        phone.say("no, she's busy right now")
        assertEquals("no, she's busy right now", phone.lastSaid())
        assertFalse(phone.session.hasPendingChoice)

        val offline = Phone(online = false)
        offline.say("call mom")
        assertEquals("Okay, cancelled.", offline.say("no, she's busy right now").text)
        assertTrue(phone.done.isEmpty() && offline.done.isEmpty())
    }

    @Test
    fun `wait keeps the question open and is no wrong answer`() {
        val phone = Phone()
        phone.say("call mom")
        repeat(4) {
            val reply = phone.say("wait")
            assertEquals("Take your time.", reply.spoken)
            assertTrue(reply.asks)
        }
        phone.say("okay go ahead")
        assertEquals(listOf("call Mom"), phone.done)
    }

    @Test
    fun `AI's own question opens the microphone and the answer finishes the request`() {
        val phone = Phone(question("What time should I set it for?"), listOf(tool("set_alarm", "{\"hour\":7,\"minute\":0,\"period\":\"am\",\"label\":null}")))
        val asked = phone.say("set an alarm")
        assertEquals("What time should I set it for?", asked.spoken)
        assertTrue(asked.asks)
        assertTrue(phone.asked.isEmpty())
        val done = phone.say("seven in the morning")
        assertTrue(done.completedAction && done.closes)
        val talk = phone.requests.last().input.map { (it as CodexInputItem.Message).text.substringBefore("\n\nNow:") }
        assertEquals(listOf("set an alarm", "What time should I set it for?", "seven in the morning"), talk)
    }

    @Test
    fun `the answer to AI's question is not taken for a command or a sum`() {
        val phone = Phone(question("What should the message say?"), text("Okay."))
        phone.say("message dad")
        phone.say("call mom")
        assertEquals("call mom", phone.lastSaid())
        assertTrue(phone.asked.isEmpty())
        // The one after that is a command again.
        phone.say("call mom")
        assertEquals(listOf("call_contact mom"), phone.asked)
    }

    @Test
    fun `never mind ends AI's question on the phone, and no still answers it`() {
        val phone = Phone(question("What time?"))
        phone.say("set an alarm")
        val reply = phone.say("never mind")
        assertTrue(reply.closes)
        assertEquals(1, phone.requests.size)

        val other = Phone(question("Every day?"), text("Okay, just once."))
        other.say("wake me at seven")
        other.say("no")
        assertEquals("no", other.lastSaid())
    }

    @Test
    fun `asking wins over acting in the same round`() {
        val phone = Phone(listOf(tool("set_alarm", "{\"hour\":7,\"minute\":0,\"period\":\"am\",\"label\":null}")) + question("Morning or evening?"))
        assertEquals("Morning or evening?", phone.say("alarm at seven or so").text)
        assertTrue(phone.asked.isEmpty())
    }

    @Test
    fun `only a real question opens the microphone`() {
        assertTrue(Phone(text("What time?")).say("set an alarm").asks)
        listOf("Paris is the capital. Want to know more?", "It's sunny. Anything else?", "Paris.").forEach {
            assertFalse(it, Phone(text(it)).say("tell me something").asks)
        }
    }

    @Test
    fun `yes to nothing asks what, and the next words are read as usual`() {
        val phone = Phone(text("Paris."))
        assertTrue(phone.say("yes").asks)
        assertEquals("Do you want me to call Mom?", phone.say("call mom").text)
        assertTrue(Phone().say("no").closes)
        // Said to music, not to the assistant.
        val music = Phone(text("Nothing is playing."))
        music.say("stop")
        assertEquals("stop", music.lastSaid())
    }

    @Test
    fun `a name the phone can't find goes to AI only when AI may know it`() {
        val phone = Phone(listOf(tool("call_contact", "{\"query\":\"mom\"}")))
        assertEquals("Do you want me to call Mom?", phone.say("call my wife").text)
        assertEquals(listOf("call_contact my wife", "call_contact mom"), phone.asked)
        val stranger = Phone().say("call Zoltan")
        assertEquals("I can't find zoltan in your contacts.", stranger.text)
        assertTrue(stranger.failed && !stranger.closes)
        // Offline the phone's own answer beats "you're offline".
        assertEquals("I can't find my wife in your contacts.", Phone(online = false).say("call my wife").text)
    }

    @Test
    fun `time and sums need no network`() {
        val phone = Phone(online = false)
        assertEquals("It's 4:32 PM.", phone.say("okay what time is it").spoken)
        assertEquals("That's 96.", phone.say("what's 12 times 8").spoken)
        assertFalse(phone.say("what's the date").asks)
    }

    @Test
    fun `a partly done or failed action stays on screen`() = runBlocking {
        fun session(output: JSONObject) = AssistantSession({ error("No AI") }) { _, _ -> output }
        val partial = JSONObject().put("ok", true).put("data", JSONObject().put("added_count", 1).put("skipped_count", 1))
        assertFalse(session(partial).respond("add task buy milk", "model", "low", "now").closes)
        val failed = JSONObject().put("ok", false).put("error", JSONObject().put("message", "Nothing is playing."))
        assertFalse(session(failed).respond("next song", "model", "low", "now").closes)
        assertTrue(session(success("Skipping to the next one.")).respond("next song", "model", "low", "now").closes)
    }

    @Test
    fun `a typed desktop chat picks by id or by words`() {
        val phone = Phone()
        val reply = phone.say("Call Rahul")
        assertEquals(listOf("id-0", "id-1"), reply.choices.map { it.id })
        assertEquals(listOf("Rahul Sharma" to "mobile ··4321", "Rahul Verma" to "work ··8800"), reply.choices.map { it.label to it.detail })
        // The text on screen is the question as it came.
        assertEquals("Which Rahul should I call, Rahul Sharma or Rahul Verma?", reply.text)
        assertEquals("Okay, calling Rahul Verma.", runBlocking { phone.session.confirm("id-1") }.text)
        assertTrue(runBlocking { phone.session.confirm("id-0") }.text.contains("expired"))
        assertEquals(listOf("call Rahul Verma"), phone.done)

        val typed = Phone()
        typed.say("Call Rahul")
        typed.say("Rahul Sharma")
        assertEquals(listOf("call Rahul Sharma"), typed.done)
    }

    @Test
    fun `answers sound right aloud`() {
        fun spoken(text: String) = AssistantSession.speakable(text)
        assertEquals("Titanoboa was about 13 meters long.", spoken("**Titanoboa** was about *13 meters* long."))
        assertEquals("Two things: Milk. Eggs", spoken("Two things:\n\n- Milk\n- Eggs"))
        assertEquals("See the paper.", spoken("See [the paper](https://nature.com/x)."))
        assertEquals("It's on nature.com now.", spoken("It's on https://www.nature.com/articles/1?x=2 now."))
        assertEquals("It's 20°C and sunny.", spoken("It's 20°C and sunny ☀️."))
        assertEquals("2 * 3 is 6, and 4*2 is 8.", spoken("2 * 3 is 6, and 4*2 is 8."))
        assertEquals("Open snake_case now.", spoken("Open `snake_case` now."))
        val long = spoken("This is one sentence of many. ".repeat(40))
        assertTrue(long.length < 440 && long.endsWith("many. The rest is on the screen."))
    }

    @Test
    fun `numbers in a receipt are said by their ending, amounts and times as they are`() = runBlocking {
        fun spoken(message: String) = runBlocking { AssistantSession({ error("No AI") }) { _, _ -> success(message) }.respond("next song", "model", "low", "now").spoken }
        assertEquals("Calling the number ending 3 2 1 0.", spoken("Calling +91 98765 43210."))
        assertEquals("Mom, ending 3 2 1 0", spoken("Mom, ··3210"))
        listOf("Paying ₹250.50 to Ravi.", "Alarm set for 7:00 AM.", "Timer for 1500 seconds.", "Due 2026-12-24.").forEach { assertEquals(it, spoken(it)) }
        assertNull(AssistantReply("Done.").say)
    }

    @Test
    fun `the demo without an account asks for a time and sets the alarm`() = runBlocking {
        var sent: JSONObject? = null
        val session = AssistantSession(DemoChatStream::stream) { name, args ->
            assertEquals("set_alarm", name)
            sent = args
            success("Your alarm is set for 7:00 AM.")
        }
        val question = session.respond("okay set an alarm", "model", "low", "now")
        assertEquals("What time should I set it for?", question.text)
        assertTrue(question.asks)
        assertTrue(session.respond("seven am please", "model", "low", "now").closes)
        assertEquals("7:0 am", sent?.let { "${it.getInt("hour")}:${it.getInt("minute")} ${it.getString("period")}" })
    }

    @Test
    fun `the prompt keeps to rules for speech and names the tool to ask with`() {
        val phone = Phone(text("Paris."))
        phone.say("What is the capital of France")
        val request = phone.requests.single()
        assertTrue(request.instructions.contains("read aloud"))
        assertFalse(request.instructions.contains("tapped the assistant"))
        val tools = (0 until request.toolDefinitions.length()).map { request.toolDefinitions.getJSONObject(it).optString("name") }
        assertEquals(1, tools.count { it == AssistantSession.ASK_USER })
        // The desktop shows a label for every tool it may see; this one is never run.
        assertFalse(AssistantSession.ASK_USER in AssistantSession.allowedTools)
    }
}

package com.vkpdeveloper.ftw.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A wrong yes places a phone call, so most of this is about what must never be one. */
class SpokenAnswerTest {
    private val callMom =
        AskedQuestion("Do you want me to call Mom?", listOf(AssistantChoice("mom", "Call", "mobile ··3210")), tool = "call_contact", botName = "Ponshi")
    private val callTom =
        AskedQuestion("I can't find Tim. Do you want me to call Tom Holland instead?", listOf(AssistantChoice("tom", "Tom Holland", "mobile ··3210")), tool = "call_contact")
    private val openApp =
        AskedQuestion("Do you mean Instagram?", listOf(AssistantChoice("ig", "Instagram")), tool = "open_app")
    private val message =
        AskedQuestion(
            "Do you want me to write \"yes go ahead\" to Mom in WhatsApp?",
            listOf(AssistantChoice("wa", "Open WhatsApp", "mobile ··3210")),
            tool = "message_contact",
        )
    private val numbers =
        AskedQuestion(
            "Which number should I call for Mom, mobile, work or home?",
            listOf(AssistantChoice("m", "Mobile", "mobile ··4321"), AssistantChoice("w", "Work", "work ··8800"), AssistantChoice("h", "Home", "home ··1199")),
            tool = "call_contact",
        )
    private val people =
        AskedQuestion(
            "Which Rahul should I call, Rahul Sharma or Rahul Verma?",
            listOf(AssistantChoice("s", "Rahul Sharma", "mobile ··4321"), AssistantChoice("v", "Rahul Verma", "work ··8800")),
            tool = "call_contact",
        )
    private val apps =
        AskedQuestion(
            "Which app should I use, WhatsApp, Telegram or Google Pay?",
            listOf(AssistantChoice("wa", "WhatsApp"), AssistantChoice("tg", "Telegram"), AssistantChoice("gp", "Google Pay")),
            tool = "pay_upi",
        )

    /** Every phrase read wrong, in one go. */
    private fun check(question: AskedQuestion, expected: List<Pair<String, SpokenAnswer>>) {
        val wrong = expected.mapNotNull { (said, answer) ->
            SpokenAnswer.read(said, question).takeIf { it != answer }?.let { "\"$said\" was $it, not $answer" }
        }
        assertEquals(question.text, "", wrong.joinToString("\n"))
    }

    private fun all(question: AskedQuestion, expected: SpokenAnswer, vararg said: String) = check(question, said.map { it to expected })

    private fun picks(question: AskedQuestion, vararg answers: Pair<String, String>) =
        check(question, answers.map { (said, id) -> said to SpokenAnswer.Pick(question.choices.first { it.id == id }) })

    @Test
    fun `yes the way people say it`() =
        all(
            callMom,
            SpokenAnswer.Yes,
            "yes", "Yes.", "yeah", "yep", "yup", "ya", "sure", "sure thing", "go ahead", "do it", "please do", "yes please", "okay",
            "ok", "alright", "yes call her", "yes, call him", "call her", "call her please", "yeah go ahead", "yeah sure go ahead", "yes yes",
            "um yes", "uh, yeah", "oh yes please", "okay go ahead", "okay yes", "yes do it", "yes, call Mom", "yes I do", "yes you can",
            "of course", "absolutely", "that's right", "correct", "confirm", "sounds good", "yes, thank you", "yes Ponshi", "yes now", "okay call mom", "okay call mom now", "okay please call mom", "yes I want you to call mom", "yes do call her", "hmm okay", "okay great",
            "yes call mom now please", "haan", "haan ji", "haan call karo", "bilkul", "kar do", "हाँ", "हां जी", "ठीक है",
        )

    @Test
    fun `no the way people say it`() =
        all(
            callMom,
            SpokenAnswer.No,
            "no", "No.", "nope", "nah", "no no", "no thanks", "no thank you", "don't", "don’t", "dont", "do not", "don't call", "don't call her",
            "no don't call her", "please don't", "stop", "stop it", "cancel", "cancel it", "okay cancel", "yes no", "yeah no", "leave it", "never mind",
            "nevermind", "forget it", "not now", "no not now", "later", "not her", "wrong person", "no it's okay", "no I'm good", "no way",
            "no need", "wait no", "actually no", "oh no", "sorry no", "nahi", "nahi nahi", "nahin", "rehne do", "नहीं", "मत करो",
            "nahi karna", "abhi nahi", "baad mein", "mat karna", "अभी नहीं",
            // How recognizers often write "no", and a "don't" with more after it than we know.
            "know", "don't you dare", "don't even think about it", "no don't do that", "stop don't call", "yes I mean no", "sure, no, cancel it", "call it off",
        )

    @Test
    fun `anything doubtful asks again and never acts`() =
        all(
            callMom,
            SpokenAnswer.Unclear,
            "", "   ", "?!", "yes?", "mom", "call", "okay call", "call mom", "do you want me to call mom", "want me to call mom",
            "me to call mom", "to call mom", "maybe", "I guess", "I think so", "I don't know", "dont know", "not sure", "sure about that", "one", "two",
            "yes bank", "yes or no", "yesterday", "guess", "chess", "yet", "year", "ear", "shore", "short", "it's okay", "go", "please", "hello", "hmm", "her", "it",
            "the", "a", "she said yes to me", "yes but she is asleep", "no yes", "no, sure", "okay so anyway", "sure looks nice", "yeah right as if", 
            "and then he said okay go ahead and it was fine", "new", "note", "now", "mobile", "okay boomer", "okay mom", "alright mom", "okay thanks", "ok thank you bye", "hello yes", "hello yeah",
            "yes and", "okay so", "okay now", "yes can you", "yeah well", "call it", "okay call it", "correct me", "yes to", "thank you",
        )

    @Test
    fun `wait and again keep the question open`() {
        all(callMom, SpokenAnswer.Wait, "wait", "hold on", "one second", "just a second", "no wait", "wait wait", "okay wait", "give me a minute", "hang on please", "ruko")
        all(callMom, SpokenAnswer.Again, "what", "what?", "sorry?", "who?", "call who?", "say that again", "huh", "what was that", "sorry what", "pardon", "repeat that please", "really?", "you sure", "are you sure?")
        all(numbers, SpokenAnswer.Again, "which ones?", "what are the options", "what are they")
    }

    @Test
    fun `the phone hearing its own question is never an answer`() {
        fun call(name: String) = AskedQuestion("Do you want me to call $name?", callMom.choices, tool = "call_contact")
        listOf(callMom, callTom, openApp, message, call("Yes Bank"), call("Han"), call("Ya Ya"), call("Karo"))
            .forEach { question ->
                val words = question.text.removeSuffix("?").split(' ')
                // Anything up to the last word, since the microphone opens as the voice ends.
                words.indices.forEach { from ->
                    val heard = words.drop(from).joinToString(" ")
                    assertNotEquals("\"$heard\"", SpokenAnswer.Yes, SpokenAnswer.read(heard, question))
                    assertFalse("\"$heard\"", SpokenAnswer.read(heard, question) is SpokenAnswer.Instead)
                }
            }
        // For a call, no part of the question counts, wherever it is from.
        listOf(callMom, callTom).forEach { question ->
            val words = question.text.removeSuffix("?").replace(".", "").split(' ')
            for (from in words.indices) for (to in from + 1..words.size) {
                val heard = words.subList(from, to).joinToString(" ")
                if (heard != "Tom Holland") assertNotEquals("\"$heard\"", SpokenAnswer.Yes, SpokenAnswer.read(heard, question))
            }
        }
    }

    @Test
    fun `one word more or less never turns a no into a yes`() {
        val yes = listOf("yes", "yeah", "sure", "okay", "go ahead", "do it", "call her", "please do", "haan")
        val no = listOf("no", "nope", "nah", "don't", "do not", "stop", "cancel", "never mind", "leave it", "not now", "nahi", "mat")
        for (y in yes) for (n in no) {
            listOf("$n $y", "$y $n", "$n, $y", "$y, $n", "um $n $y", "$y $n please").forEach {
                assertNotEquals("\"$it\"", SpokenAnswer.Yes, SpokenAnswer.read(it, callMom))
            }
        }
        // A word nobody planned for, anywhere in a yes.
        for (y in yes) for (extra in listOf("dad", "tomorrow", "not", "never", "unless", "if", "why", "banana", "her sister", "someone else")) {
            listOf("$y $extra", "$extra $y").forEach { assertNotEquals("\"$it\"", SpokenAnswer.Yes, SpokenAnswer.read(it, callMom)) }
        }
    }

    @Test
    fun `the only choice called by name`() {
        all(openApp, SpokenAnswer.Yes, "yes instagram", "open it", "launch it", "yes open instagram")
        all(callTom, SpokenAnswer.Yes, "yes tom holland", "yes call tom")
        all(callTom, SpokenAnswer.Unclear, "tom", "holland", "tim", "tom hanks")
        all(message, SpokenAnswer.Yes, "yes", "send it", "yes send it", "open whatsapp", "write it")
        // The quoted message is not part of the question.
        all(message, SpokenAnswer.Unclear, "mom", "whatsapp")
    }

    @Test
    fun `a yes to several choices never picks one`() {
        listOf("yes", "yeah", "sure", "okay", "go ahead", "yes please", "call her", "do it").forEach {
            assertEquals(it, SpokenAnswer.Yes, SpokenAnswer.read(it, numbers))
        }
        listOf("any", "either", "both", "mobile or work", "not mobile", "no mobile", "one", "1", "a", "um", "the number", "call", "mom", "rahul").forEach {
            assertFalse(it, SpokenAnswer.read(it, numbers) is SpokenAnswer.Pick)
        }
        // "Varma" is nearly as close to Sharma.
        all(people, SpokenAnswer.Unclear, "varma", "rahul", "call rahul", "the one", "not rahul verma", "no, sharmaa")
    }

    @Test
    fun `choosing by place, name, kind and last digits`() {
        picks(
            numbers,
            "the first one" to "m", "first" to "m", "number one" to "m", "second" to "w", "the second one please" to "w", "number two" to "w",
            "two" to "w", "2" to "w", "option 3" to "h", "the third" to "h", "last one" to "h", "the last one" to "h", "um the second one" to "w",
            "no, the second one" to "w", "I meant the first one" to "m",
            "mobile" to "m", "Mobile." to "m", "work" to "w", "the work one" to "w", "her work number" to "w", "call her mobile" to "m",
            "use the home one" to "h", "yes, mobile" to "m", "okay work" to "w", "cell phone" to "m", "office" to "w", "call mobile please" to "m",
            "the one ending 4321" to "m", "ending in 8800" to "w", "eight eight zero zero" to "w", "four three two one" to "m",
            "last four digits 1199" to "h", "ending four three two one" to "m",
        )
        picks(people, "sharma" to "s", "rahul verma" to "v", "Verma please" to "v", "call sharma" to "s", "rahul sharma" to "s", "the work one" to "v")
        picks(apps, "whatsapp" to "wa", "what's app" to "wa", "gpay" to "gp", "google pay" to "gp", "use telegram" to "tg", "with telegram please" to "tg", "telegraph" to "tg")
        all(numbers, SpokenAnswer.Unclear, "the fourth one", "ending 9999", "number seven")
        all(numbers, SpokenAnswer.No, "none of these", "none", "neither", "none of them", "no none of those", "cancel")
    }

    @Test
    fun `a name that is only close is never called without asking`() {
        val rahuls = AskedQuestion(
            "Which Rahul should I call, Rahul Mehta or Rahul Verma?",
            listOf(AssistantChoice("m", "Rahul Mehta", "Mobile ··4321"), AssistantChoice("v", "Rahul Verma", "Mobile ··8800")),
            tool = "call_contact",
        )
        // Another person altogether, so they are looked up.
        instead(rahuls, "Rahul Sharma", "call rahul sharma")
        instead(rahuls, "Rahul Mehra", "call rahul mehra")
        instead(rahuls, "no, Rahul Mehra please", "call rahul mehra")
        instead(people, "rahul gandhi", "call rahul gandhi")
        // Likely misheard: worth asking about, not calling.
        check(people, listOf("sharmaa" to SpokenAnswer.Pick(people.choices[0], sure = false)))
        check(numbers, listOf("mobiles" to SpokenAnswer.Pick(numbers.choices[0], sure = false)))
        picks(rahuls, "rahul mehta" to "m", "mehta" to "m", "call rahul verma please" to "v")
    }

    @Test
    fun `an option said as a question is asked about, not taken`() {
        val verma = SpokenAnswer.Pick(people.choices[1], sure = false)
        check(people, listOf("Rahul Verma?" to verma, "Verma?" to verma, "the second one?" to verma))
        all(openApp, SpokenAnswer.Unclear, "Instagram?")
        all(message, SpokenAnswer.Unclear, "WhatsApp?")
    }

    @Test
    fun `yes to somebody who wasn't found is no yes to somebody else`() {
        fun question(text: String) = AskedQuestion(text, listOf(AssistantChoice("m", "Mohit", "Mobile ··3210")), tool = "call_contact")
        val mohit = question("I can't find Rohit. Do you want me to call Mohit instead?")
        all(mohit, SpokenAnswer.Yes, "yes", "yes call Mohit", "yes, call him", "okay call Mohit")
        instead(mohit, "yes, call Rohit", "call Rohit")
        listOf("yes Rohit", "okay call Rohit", "yes please call Rohit", "Rohit").forEach {
            assertNotEquals(it, SpokenAnswer.Yes, SpokenAnswer.read(it, mohit))
        }
        val mobile = AskedQuestion(
            "I don't see a work number for Mohit. Do you want me to call the mobile one?",
            listOf(AssistantChoice("m", "Call", "Mobile ··3210")), tool = "call_contact",
        )
        all(mobile, SpokenAnswer.Yes, "yes", "yes, call the mobile one", "yes call him")
        listOf("yes, call work", "yes, the work number", "okay call his work number").forEach {
            assertNotEquals(it, SpokenAnswer.Yes, SpokenAnswer.read(it, mobile))
        }
    }

    @Test
    fun `mom is still mom when she is saved as Maa`() {
        fun maa(text: String) = AskedQuestion(text, listOf(AssistantChoice("maa", "Call", "Mobile ··3210")), tool = "call_contact", alias = "mom")
        all(maa("Do you want me to call Maa?"), SpokenAnswer.Yes, "yes, call mom", "yes call my mom", "okay call mom", "yes call Maa")
        all(maa("Do you want me to call Maa?"), SpokenAnswer.Unclear, "mom", "okay mom")
        // Only sounds like her: "mom" is not a yes to that.
        assertNotEquals(SpokenAnswer.Yes, SpokenAnswer.read("yes, call mom", maa("I can't find Mom. Do you want me to call Mummy Sunita instead?")))
    }

    @Test
    fun `a yes in the words of the thing itself`() {
        val alarm = AskedQuestion("Do you want me to turn off your 7:00 AM alarm?", listOf(AssistantChoice("a", "Turn off")), tool = "turn_off_alarm")
        all(
            alarm, SpokenAnswer.Yes,
            "yes", "yes please turn it off", "yes, switch it off", "turn it off", "yes turn off the alarm", "yes, cancel it", "yeah stop it",
            "yes please cancel the alarm", "yes, cancel", "cancel my alarm", "cancel alarm", "okay stop the alarm",
        )
        // Alone, "cancel" is as likely about the question, and an alarm left on does less harm.
        all(alarm, SpokenAnswer.No, "no", "cancel", "cancel it", "no, cancel it", "don't turn it off", "yes, no", "leave it", "okay cancel", "don't cancel my alarm")
        all(alarm, SpokenAnswer.Unclear, "yes, cancel it?", "alarm", "turn off your 7 AM alarm")
        val settings = AskedQuestion(
            "Something else turned Do Not Disturb on, so I can't turn it off. Do you want me to open its settings?",
            listOf(AssistantChoice("d", "Open settings")), tool = "set_do_not_disturb",
        )
        all(settings, SpokenAnswer.Yes, "yes", "yes open them", "open settings", "yes, open its settings", "yeah open the settings")
        all(settings, SpokenAnswer.No, "no", "never mind")
        val habit = AskedQuestion("Do you mean Morning walk?", listOf(AssistantChoice("h", "Morning walk")), tool = "set_habit_done")
        all(habit, SpokenAnswer.Yes, "yes mark it done", "mark it as done", "yes I did it", "yes")
        val task = AskedQuestion("Do you mean \"Buy milk\"?", listOf(AssistantChoice("t", "Buy milk")), tool = "finish_task")
        all(task, SpokenAnswer.Yes, "yes I finished it", "yes, tick it off", "yes that's done")
        val spend = AskedQuestion("Do you want me to log ₹250 for Lunch?", listOf(AssistantChoice("s", "Log spend")), tool = "save_from_screen")
        all(spend, SpokenAnswer.Yes, "yes log it", "yes, add it", "save it")
    }

    private fun instead(question: AskedQuestion, said: String, request: String, corrects: Boolean? = null) {
        val answer = SpokenAnswer.read(said, question)
        assertTrue("\"$said\" was $answer", answer is SpokenAnswer.Instead)
        answer as SpokenAnswer.Instead
        // The router takes "yes," and "actually" off itself.
        assertEquals("\"$said\"", request.lowercase(), AssistantCommandRouter.readings(answer.request).first().lowercase())
        if (corrects != null) assertEquals("\"$said\"", corrects, answer.corrects)
    }

    @Test
    fun `a changed mind is a new request`() {
        instead(callMom, "no, call Dad", "call Dad")
        instead(callMom, "no call dad instead", "call dad")
        instead(callMom, "call Dad", "call Dad")
        instead(callMom, "yes, call Dad", "call Dad")
        instead(callMom, "wait, call Dad", "call Dad")
        instead(callMom, "actually set a timer for 5 minutes", "set a timer for 5 minutes")
        instead(callMom, "set a timer for 5 minutes", "set a timer for 5 minutes")
        instead(callMom, "no what's the weather", "what's the weather")
        instead(callMom, "text her that I'm late", "text her that I'm late")
        instead(callMom, "no, Dad", "Dad", corrects = true)
        instead(callMom, "I meant Dad", "Dad", corrects = true)
        instead(callMom, "Dad instead", "Dad", corrects = true)
        instead(numbers, "no, call Dad", "call Dad")
    }

    @Test
    fun `not doing something is never turned into doing it`() {
        listOf("don't call Dad", "no don't call Dad", "do not call Dad", "never call Dad", "not Dad", "no don't open WhatsApp", "please don't set a timer for 5 minutes")
            .forEach { said ->
                val answer = SpokenAnswer.read(said, callMom)
                assertNotEquals(said, SpokenAnswer.Yes, answer)
                if (answer is SpokenAnswer.Instead) assertTrue("$said was $answer", Regex("(?i)\\b(don't|not|never)\\b").containsMatchIn(answer.request))
            }
    }

    @Test
    fun `bare answers with no question to compare`() {
        listOf("yes", "yes please", "okay", "sure", "haan ji").forEach { assertTrue(it, SpokenAnswer.isYes(it)) }
        listOf("yes call mom", "okay Paris", "sure is hot", "save this", "log this", "play this", "").forEach { assertFalse(it, SpokenAnswer.isYes(it)) }
        listOf("no", "never mind", "cancel").forEach { assertTrue(it, SpokenAnswer.isNo(it)) }
        listOf("never mind", "cancel", "forget it", "no thanks", "stop", "okay cancel", "no, never mind").forEach { assertTrue(it, SpokenAnswer.isDismissal(it)) }
        // These may well be the answer to "Every day?".
        listOf("no", "nope", "not today", "yes", "seven").forEach { assertFalse(it, SpokenAnswer.isDismissal(it)) }
    }
}

package com.vkpdeveloper.ftw.chatgpt

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetYourBotInterpreterTest {
    private fun answer(action: String, value: String? = null, preset: String? = null) = JSONObject()
        .put("action", action)
        .put("value", value ?: JSONObject.NULL)
        .put("preset", preset ?: JSONObject.NULL)

    private fun apply(stage: MeetYourBotStage, persona: ChatGptPersona, arguments: JSONObject) =
        MeetYourBotInterpreter.interpret(stage, persona, arguments, 2026)

    @Test
    fun `extracted short and multiword bot names advance to voice`() {
        listOf("Momo", "Blue Moon", "नीला चाँद").forEach { name ->
            val update = apply(MeetYourBotStage.BOT_NAME, ChatGptPersona(), answer("bot_name", name))

            assertEquals(name, update.persona.botName)
            assertEquals(MeetYourBotStage.VOICE, update.stage)
        }
    }

    @Test
    fun `setup saves extracted answers through the full workflow`() {
        val named = apply(MeetYourBotStage.BOT_NAME, ChatGptPersona(), answer("bot_name", "Momo"))
        val voiced = apply(named.stage, named.persona, answer("voice", preset = "warm"))
        val user = apply(voiced.stage, voiced.persona, answer("user_name", "Vaibhav Kumar"))
        val finished = apply(user.stage, user.persona, answer("birth_year", "2001"))

        assertEquals(MeetYourBotStage.USER_NAME, voiced.stage)
        assertEquals(MeetYourBotStage.USER_AGE, user.stage)
        assertEquals(MeetYourBotStage.HANDOFF, finished.stage)
        assertEquals(ChatGptPersona("Momo", ChatGptPersonaPreset.WARM, userName = "Vaibhav Kumar", birthYear = 2001), finished.persona)
    }

    @Test
    fun `voice changes do not consume the name or age question`() {
        val original = ChatGptPersona(userName = "Vaibhav", birthYear = 2001)
        listOf(MeetYourBotStage.USER_NAME, MeetYourBotStage.USER_AGE).forEach { stage ->
            val update = apply(stage, original, answer("voice", preset = "pragmatic"))

            assertEquals(stage, update.stage)
            assertEquals(ChatGptPersonaPreset.PRAGMATIC, update.persona.preset)
            assertEquals(original.userName, update.persona.userName)
            assertEquals(original.birthYear, update.persona.birthYear)
        }
    }

    @Test
    fun `custom directions and later name corrections preserve collected details`() {
        val original = ChatGptPersona(userName = "Vaibhav")
        val voiced = apply(MeetYourBotStage.USER_AGE, original, answer("voice", "Talk like my older sister", "custom"))
        val renamed = apply(voiced.stage, voiced.persona, answer("bot_name", "Blue Moon"))
        val corrected = apply(renamed.stage, renamed.persona, answer("user_name", "VK"))

        assertEquals(ChatGptPersonaPreset.CUSTOM, corrected.persona.preset)
        assertEquals("Talk like my older sister", corrected.persona.customInstructions)
        assertEquals("Blue Moon", corrected.persona.botName)
        assertEquals("VK", corrected.persona.userName)
        assertEquals(MeetYourBotStage.USER_AGE, corrected.stage)
    }

    @Test
    fun `explicit skips preserve bot name and clear declined personal answers`() {
        val persona = ChatGptPersona(botName = "Momo", userName = "VK", birthYear = 2001)
        val name = apply(MeetYourBotStage.BOT_NAME, persona, answer("skip"))
        val voice = apply(MeetYourBotStage.VOICE, persona, answer("skip"))
        val user = apply(MeetYourBotStage.USER_NAME, persona, answer("skip"))
        val age = apply(MeetYourBotStage.USER_AGE, persona, answer("skip"))

        assertEquals(persona, name.persona)
        assertEquals(MeetYourBotStage.VOICE, name.stage)
        assertEquals(persona, voice.persona)
        assertEquals(MeetYourBotStage.HANDOFF, voice.stage)
        assertEquals("", user.persona.userName)
        assertEquals(MeetYourBotStage.USER_AGE, user.stage)
        assertEquals(0, age.persona.birthYear)
        assertEquals(MeetYourBotStage.HANDOFF, age.stage)
    }

    @Test
    fun `invalid tool output is rejected instead of silently normalized or skipping`() {
        val invalid = listOf(
            MeetYourBotStage.BOT_NAME to answer("bot_name", " "),
            MeetYourBotStage.BOT_NAME to answer("bot_name", "x".repeat(41)),
            MeetYourBotStage.USER_NAME to answer("user_name", "x".repeat(61)),
            MeetYourBotStage.VOICE to answer("voice", preset = "unknown"),
            MeetYourBotStage.VOICE to answer("voice", preset = "custom"),
            MeetYourBotStage.USER_AGE to answer("birth_year", "18"),
            MeetYourBotStage.USER_AGE to answer("birth_year", "I was born in 2001"),
            MeetYourBotStage.USER_AGE to answer("birth_year", "2027"),
            MeetYourBotStage.USER_AGE to answer("skip", "2001"),
            MeetYourBotStage.USER_NAME to answer("birth_year", "2001"),
            MeetYourBotStage.BOT_NAME to answer("voice", preset = "warm"),
            MeetYourBotStage.INTRO to answer("bot_name", "Momo"),
            MeetYourBotStage.HANDOFF to answer("bot_name", "Momo"),
            MeetYourBotStage.USER_NAME to answer("unknown", "VK"),
            MeetYourBotStage.BOT_NAME to answer("bot_name", "Momo", "warm"),
            MeetYourBotStage.BOT_NAME to answer("bot_name").put("value", 42),
        )
        invalid.forEach { (stage, arguments) ->
            assertTrue("Accepted $arguments during $stage", runCatching { apply(stage, ChatGptPersona(), arguments) }.isFailure)
        }
    }

    @Test
    fun `setup exposes only its strict answer tool and no tool during greetings`() {
        MeetYourBotStage.entries.forEach { stage ->
            val definitions = MeetYourBotInterpreter.definitions(stage)
            if (stage == MeetYourBotStage.INTRO || stage == MeetYourBotStage.HANDOFF) {
                assertEquals(0, definitions.length())
            } else {
                assertEquals(1, definitions.length())
                val tool = definitions.getJSONObject(0)
                assertEquals(MeetYourBotInterpreter.TOOL_NAME, tool.getString("name"))
                assertTrue(tool.getBoolean("strict"))
                val schema = tool.getJSONObject("parameters")
                assertEquals(3, schema.getJSONArray("required").length())
                assertEquals(false, schema.getBoolean("additionalProperties"))
            }
        }
    }

    @Test
    fun `retry preserves a saved setup answer after the latest user message`() {
        val input = listOf(
            CodexInputItem.Message("assistant", "What should I call you?"),
            CodexInputItem.Message("user", "Let's name it Blue Moon"),
            CodexInputItem.Raw("""{"type":"function_call","name":"update_bot_setup"}"""),
            CodexInputItem.ToolResult("saved", """{"ok":true,"next_question":"VOICE"}"""),
            CodexInputItem.Message("assistant", "Partial failed reply"),
        )

        assertEquals(3, MeetYourBotInterpreter.savedAnswerIndex(input))
        assertEquals(null, MeetYourBotInterpreter.savedAnswerIndex(input + CodexInputItem.Message("user", "What voices are there?")))
        assertEquals(null, MeetYourBotInterpreter.savedAnswerIndex(input.take(3) + CodexInputItem.ToolResult("failed", """{"ok":false}""")))
        assertEquals(null, MeetYourBotInterpreter.savedAnswerIndex(input.take(3) + CodexInputItem.ToolResult("malformed", "invalid")))
        assertEquals(null, MeetYourBotInterpreter.savedAnswerIndex(emptyList()))

        val rejectedExtraCall = input.take(3) + listOf(
            CodexInputItem.Raw("""{"type":"function_call","name":"update_bot_setup"}"""),
            input[3],
            CodexInputItem.ToolResult("duplicate", """{"ok":false}"""),
        )
        assertEquals(5, MeetYourBotInterpreter.savedAnswerIndex(rejectedExtraCall))
    }
}

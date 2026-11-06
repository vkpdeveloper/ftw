package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.ai.voice.VoiceConfig
import com.vkpdeveloper.ftw.ai.voice.VoiceLanguages
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceLanguagesTest {
    @Test
    fun `reply line follows the languages picked`() {
        assertNull(VoiceLanguages.replyLine(VoiceConfig()))
        assertNull(VoiceLanguages.replyLine(VoiceConfig(speakIn = listOf("en-IN"))))
        assertEquals(
            "They speak English and Hindi, often mixed. Reply in the language of their last message, mixing the way they do.",
            VoiceLanguages.replyLine(VoiceConfig(speakIn = listOf("en-IN", "hi-IN"))),
        )
        assertEquals("Always reply in Tamil.", VoiceLanguages.replyLine(VoiceConfig(speakIn = listOf("en-IN", "hi-IN"), replyIn = "ta-IN")))
    }

    @Test
    fun `config json keeps at most four real languages`() {
        val json = JSONObject("""{"speakIn":["en-IN","hi-IN","hi-IN","","ta-IN","te-IN","kn-IN"],"replyIn":"!!","answerOnLockScreen":true}""")
        val config = VoiceConfig.fromJson(json)
        assertEquals(listOf("en-IN", "hi-IN", "ta-IN", "te-IN"), config.speakIn)
        assertEquals("", config.replyIn)
        assertEquals(config, VoiceConfig.fromJson(config.toJson()))
    }
}

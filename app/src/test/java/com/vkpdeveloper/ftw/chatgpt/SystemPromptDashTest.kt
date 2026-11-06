package com.vkpdeveloper.ftw.chatgpt

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Models copy the style of their prompt, so the prompt that bans long dashes uses none (C31). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SystemPromptDashTest {
    @Test
    fun `no rendered prompt has an em or en dash`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val stages = listOf<MeetYourBotStage?>(null) + MeetYourBotStage.entries
        ChatGptPersonaPreset.entries.forEach { preset ->
            stages.forEach { stage ->
                val prompt = ChatGptSystemPrompt.text(app, persona = ChatGptPersona(preset = preset), meetYourBotStage = stage)
                assertFalse("${preset.id} $stage", prompt.contains('—') || prompt.contains('–'))
            }
        }
    }
}

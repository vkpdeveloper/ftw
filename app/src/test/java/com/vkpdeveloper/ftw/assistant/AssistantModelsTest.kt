package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.chatgpt.network.CodexModel
import com.vkpdeveloper.ftw.chatgpt.network.CodexModelsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantModelsTest {
    private fun model(id: String, vararg efforts: String) =
        CodexModel(id, id, null, efforts.lastOrNull(), efforts.toList(), null)

    @Test
    fun `fast model is the light default at its lowest effort`() {
        val models = listOf(model("big", "low", "high"), model(CodexModelsRepository.DEFAULT_MODEL, "minimal", "low", "medium"))
        assertEquals(CodexModelsRepository.DEFAULT_MODEL to "minimal", AssistantModels.fast(models))
    }

    @Test
    fun `without the default it takes the first model's quickest effort`() {
        assertEquals("big" to "low", AssistantModels.fast(listOf(model("big", "medium", "low"))))
        assertEquals("big" to "high", AssistantModels.fast(listOf(model("big", "high"))))
        assertEquals(CodexModelsRepository.DEFAULT_MODEL to "low", AssistantModels.fast(emptyList()))
    }

    @Test
    fun `contact names reach only on-device speech`() {
        val hints = AssistantTools.SpeechHints(apps = listOf("WhatsApp"), contacts = listOf("Shubha"))
        assertFalse("Shubha" in hints.forRecognizer(onDevice = false))
        assertTrue("Shubha" in hints.forRecognizer(onDevice = true))
    }
}

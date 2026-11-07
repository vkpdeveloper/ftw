package com.vkpdeveloper.ftw.assistant

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechHintsTest {
    @Test
    fun `contact names reach only on-device speech`() {
        val hints = AssistantTools.SpeechHints(apps = listOf("WhatsApp"), contacts = listOf("Shubha"))
        assertFalse("Shubha" in hints.forRecognizer(onDevice = false))
        assertTrue("Shubha" in hints.forRecognizer(onDevice = true))
    }
}

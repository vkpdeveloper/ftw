package com.vkpdeveloper.ftw.assistant.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordEligibilityTest {
    private val eligible =
        WakeWordConditions(
            wakeWordEnabled = true,
            assistantEnabled = true,
            chatGptEnabled = true,
            defaultLauncher = true,
            screenOn = true,
            unlocked = true,
            microphonePermission = true,
            microphoneAvailable = true,
            modelsReady = true,
            sessionInProgress = false,
        )

    @Test
    fun `listens only when every condition holds`() {
        assertTrue(WakeWordEligibility.shouldListen(eligible))
    }

    @Test
    fun `any condition going false stops listening`() {
        val blockers =
            listOf<Pair<String, WakeWordConditions>>(
                "wake word off" to eligible.copy(wakeWordEnabled = false),
                "assistant off" to eligible.copy(assistantEnabled = false),
                "chatgpt off" to eligible.copy(chatGptEnabled = false),
                "not default launcher" to eligible.copy(defaultLauncher = false),
                "screen off" to eligible.copy(screenOn = false),
                "locked" to eligible.copy(unlocked = false),
                "no permission" to eligible.copy(microphonePermission = false),
                "mic unavailable" to eligible.copy(microphoneAvailable = false),
                "models missing" to eligible.copy(modelsReady = false),
                "session running" to eligible.copy(sessionInProgress = true),
            )

        for ((reason, conditions) in blockers) {
            assertFalse(reason, WakeWordEligibility.shouldListen(conditions))
        }
    }

    @Test
    fun `a locked screen releases the mic but keeps the service alive`() {
        // Nothing may start a microphone service from the background, so a service that stops
        // on lock or on an assistant session could not arm itself again.
        assertFalse(WakeWordEligibility.shouldStopService(eligible.copy(unlocked = false)))
        assertFalse(WakeWordEligibility.shouldStopService(eligible.copy(screenOn = false)))
        assertFalse(WakeWordEligibility.shouldStopService(eligible.copy(sessionInProgress = true)))
        assertFalse(WakeWordEligibility.shouldStopService(eligible.copy(microphoneAvailable = false)))
    }

    @Test
    fun `settings and permission changes stop the service outright`() {
        assertTrue(WakeWordEligibility.shouldStopService(eligible.copy(wakeWordEnabled = false)))
        assertTrue(WakeWordEligibility.shouldStopService(eligible.copy(assistantEnabled = false)))
        assertTrue(WakeWordEligibility.shouldStopService(eligible.copy(chatGptEnabled = false)))
        assertTrue(WakeWordEligibility.shouldStopService(eligible.copy(defaultLauncher = false)))
        assertTrue(WakeWordEligibility.shouldStopService(eligible.copy(microphonePermission = false)))
        assertFalse(WakeWordEligibility.shouldStopService(eligible))
    }

    @Test
    fun `one utterance cannot fire twice`() {
        val cooldown = WakeWordCooldown(windowMillis = 2000)

        assertTrue(cooldown.accept(10_000))
        assertFalse("same utterance, 300 ms later", cooldown.accept(10_300))
        assertFalse("still inside the window", cooldown.accept(11_999))
        assertTrue("window elapsed", cooldown.accept(12_000))
    }

    @Test
    fun `the refractory window is two seconds`() {
        assertEquals(2000L, WakeWordCooldown.COOLDOWN_MILLIS)
    }

    @Test
    fun `keywords file holds the bpe tokens the model expects`() {
        // "ACTIVATE" is matched as sentencepiece tokens, not as a word. The leading character
        // is U+2581. Getting this wrong silently never matches.
        assertEquals("▁ ACT IV ATE :2.0 #0.25\n", WakeWordModels.keywordsFileContent())
    }
}

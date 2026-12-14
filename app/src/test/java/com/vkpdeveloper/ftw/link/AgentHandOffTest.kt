package com.vkpdeveloper.ftw.link

import android.app.Application
import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AgentHandOffTest {
    private val bank = "com.example.shop"
    private val otp = AgentHandOff.Field("com.example.shop:id/otp", "Enter code", Rect(40, 900, 1040, 1000))
    private val otpScreen = AgentHandOff.Look(bank, setOf("Verify your number", "We sent a code to ••• 42", "Resend code", "Verify"), listOf(otp))
    private val homeScreen = AgentHandOff.Look(bank, setOf("Your orders", "Track", "Buy again"), emptyList())

    private fun given(
        kind: AgentHandOff.Kind,
        pkg: String = bank,
        label: String? = null,
        field: AgentHandOff.Field? = null,
        words: Set<String> = emptySet(),
        dialog: Boolean = false,
    ) = AgentHandOff.Given(1, kind, pkg, label, field, words, dialog)

    /** Judges at each time in [times] with the same front app and screen; the last answer. */
    private fun judgeOver(given: AgentHandOff.Given, front: String?, look: AgentHandOff.Look?, vararg times: Long): AgentHandOff.End? =
        times.map { AgentHandOff.judge(given, front, look, it) }.last()

    @Test
    fun `an OTP is not done while the person reads the code in Messages`() {
        val step = given(AgentHandOff.Kind.AGENT, field = otp, words = otpScreen.words)
        assertNull(judgeOver(step, "com.google.android.apps.messaging", null, 0, 5_000, 60_000))
        // Back, typing: the field is still there.
        assertNull(judgeOver(step, bank, otpScreen.copy(), 61_000, 62_000, 63_000))
    }

    @Test
    fun `an OTP ends once its field is gone and stays gone`() {
        val step = given(AgentHandOff.Kind.AGENT, field = otp, words = otpScreen.words)
        assertNull(AgentHandOff.judge(step, bank, otpScreen, 0))
        // One redraw without the field doesn't count.
        assertNull(AgentHandOff.judge(step, bank, homeScreen, 1_000))
        assertNull(AgentHandOff.judge(step, bank, otpScreen, 1_300))
        assertNull(AgentHandOff.judge(step, bank, homeScreen, 2_000))
        val end = AgentHandOff.judge(step, bank, homeScreen, 2_000 + AgentHandOff.SETTLE_MS)
        assertEquals("changed", end?.why)
        assertEquals("the field it was on is gone, so the screen moved on", end?.what)
    }

    @Test
    fun `the keyboard moving the field doesn't end it`() {
        val noId = otp.copy(id = null)
        val step = given(AgentHandOff.Kind.SECRET, field = noId)
        val moved = otpScreen.copy(fields = listOf(noId.copy(bounds = Rect(40, 500, 1040, 600))))
        assertNull(judgeOver(step, bank, moved, 0, 2_000, 5_000))
    }

    @Test
    fun `Done and Cancel end any step at once`() {
        val step = given(AgentHandOff.Kind.SECRET, field = otp)
        step.answer = "done"
        assertEquals(AgentHandOff.End("done", "the person tapped Done"), AgentHandOff.judge(step, "com.whatsapp", null, 0))
        val other = given(AgentHandOff.Kind.MONEY, label = "Pay")
        other.answer = "cancelled"
        assertEquals("cancelled", AgentHandOff.judge(other, null, null, 0)?.why)
    }

    @Test
    fun `a payment ends when its button is gone, not when the payment app opens`() {
        val pay = AgentHandOff.Look(bank, setOf("Total ₹499", "Pay ₹499"), emptyList())
        val step = given(AgentHandOff.Kind.MONEY, label = "Pay ₹499")
        assertNull(judgeOver(step, "com.google.android.apps.nbu.paisa.user", null, 0, 30_000))
        assertNull(judgeOver(step, bank, pay, 31_000, 33_000))
        val done = AgentHandOff.Look(bank, setOf("Order placed"), emptyList())
        assertEquals("“Pay ₹499” is gone from the screen", judgeOver(step, bank, done, 34_000, 34_000 + AgentHandOff.SETTLE_MS)?.what)
    }

    @Test
    fun `a permission dialog ends once it closes`() {
        val dialog = "com.google.android.permissioncontroller"
        val step = given(AgentHandOff.Kind.SECURITY, pkg = dialog, label = "Allow", dialog = true)
        assertNull(AgentHandOff.judge(step, dialog, null, 0))
        assertNull(AgentHandOff.judge(step, bank, null, 100))
        assertEquals(AgentHandOff.End("changed", "the dialog closed"), AgentHandOff.judge(step, bank, null, 100 + AgentHandOff.AWAY_MS))
    }

    @Test
    fun `an install ends only on Android's word or the notification`() {
        val step = given(AgentHandOff.Kind.INSTALL, pkg = "com.android.vending")
        assertNull(judgeOver(step, bank, homeScreen, 0, 10_000))
        step.installed = "installed Spotify (com.spotify.music)"
        assertEquals(AgentHandOff.End("done", "installed Spotify (com.spotify.music)"), AgentHandOff.judge(step, bank, homeScreen, 11_000))
    }

    @Test
    fun `with nothing to watch, most of the screen changing ends it`() {
        val step = given(AgentHandOff.Kind.AGENT, words = otpScreen.words)
        val same = otpScreen.copy(words = otpScreen.words - "Resend code")
        assertNull(judgeOver(step, bank, same, 0, 5_000))
        assertEquals("the screen changed", judgeOver(step, bank, homeScreen, 6_000, 6_000 + AgentHandOff.SETTLE_MS)?.what)
    }

    @Test
    fun `a screen that is off or locked never ends it`() {
        val step = given(AgentHandOff.Kind.AGENT, field = otp)
        assertNull(judgeOver(step, null, null, 0, 60_000))
    }

    @Test
    fun `a wait looks again soon only while an end is being timed`() {
        val step = given(AgentHandOff.Kind.AGENT, field = otp, words = otpScreen.words)
        AgentHandOff.judge(step, bank, otpScreen, 0)
        assertFalse(AgentHandOff.settling(step))
        AgentHandOff.judge(step, bank, homeScreen, 1_000)
        assertTrue(AgentHandOff.settling(step))
        AgentHandOff.judge(step, bank, otpScreen, 1_300)
        assertFalse(AgentHandOff.settling(step))
        val dialog = given(AgentHandOff.Kind.INSTALL, pkg = "com.google.android.packageinstaller", dialog = true)
        AgentHandOff.judge(dialog, "com.example.launcher", null, 5_000)
        assertTrue(AgentHandOff.settling(dialog))
    }
}

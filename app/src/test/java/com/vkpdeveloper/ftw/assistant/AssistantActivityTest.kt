package com.vkpdeveloper.ftw.assistant

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.ai.AiMode
import com.vkpdeveloper.ftw.data.Prefs
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h800dp-port-notnight-xhdpi")
// The bar only counts as open once it has really been drawn.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantActivityTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val opened = mutableListOf<ActivityController<AssistantActivity>>()

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        Prefs(context).aiMode = AiMode.ON
        Prefs(context).textSizeScale = 1.2f
    }

    /** With a bar left alive, the screens of later test classes never settle. */
    @After
    fun closeBars() {
        ShadowChoreographer.setPaused(true)
        opened.forEach { it.close() }
        pass(1_000)
    }

    @Test
    fun `turning the phone keeps the talk and follows the new shape`() {
        val controller = build(AssistantActivity.intent(context)).setup()
        val before = controller.get()
        assertEquals(1.2f, before.resources.configuration.fontScale, 0.01f)
        controller.configurationChange(
            Configuration(context.resources.configuration).apply {
                orientation = Configuration.ORIENTATION_LANDSCAPE
                screenWidthDp = 800
                screenHeightDp = 400
                uiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
            }
        )
        assertSame(before, controller.get())
        assertFalse(before.isDestroyed)
        val now = before.resources.configuration
        assertEquals(800, now.screenWidthDp)
        assertEquals(Configuration.UI_MODE_NIGHT_YES, now.uiMode and Configuration.UI_MODE_NIGHT_MASK)
    }

    @Test
    fun `asked for again while it is going away, it stays`() {
        val controller = open()
        val bar = controller.get()
        // Left alone, each frame of the closing animation moves the clock on by itself.
        ShadowChoreographer.setPaused(true)
        bar.close()
        pass(100)
        assertFalse("it is still on its way out", bar.isFinishing)
        controller.pause().newIntent(AssistantActivity.intent(context)).resume()
        pass(1_000)
        assertFalse(bar.isFinishing)
        bar.close()
        pass(1_000)
        assertTrue(bar.isFinishing)
    }

    @Test
    fun `closing goes home, but never over an app that covers the bar`() {
        open(overHome = true).get().close()
        pass(1_000)
        assertEquals(MainActivity::class.java.name, shadowOf(context).nextStartedActivity?.component?.className)

        val covered = open(overHome = true).pause().get()
        covered.close()
        pass(1_000)
        assertTrue(covered.isFinishing)
        assertNull(shadowOf(context).nextStartedActivity)
    }

    /** Only Android's own gesture brings the screen along. */
    @Test
    fun `a headset button doesn't ask about the screen of an earlier talk`() {
        ScreenContext.latest.value = mail
        build(headsetButton).setup()
        assertNull(ScreenContext.latest.value)
    }

    /** Android keeps what the gesture opens apart from what a button opens, so it would make a second bar. */
    @Test
    fun `asked for another way while it is open, it stays the only one`() {
        val bar = open().get()
        ScreenContext.latest.value = mail
        ShadowChoreographer.setPaused(true)
        bar.close()
        pass(100)
        assertTrue(build(headsetButton).create().get().isFinishing)
        pass(1_000)
        assertFalse("the open one goes on", bar.isFinishing)
        assertEquals("over the same screen", mail, ScreenContext.latest.value)
    }

    /** With the assistant itself in front, Android has no screen to hand over. */
    @Test
    fun `a second gesture keeps the screen the first one saw`() {
        open()
        ScreenContext.latest.value = mail
        val session = Robolectric.buildService(FtwVoiceSessionService::class.java).create().get().onNewSession(null)
        shadowOf(session).create()
        session.onShow(Bundle(), VoiceInteractionSession.SHOW_WITH_ASSIST)
        session.onHandleAssist(null, null, null)
        assertEquals(mail, ScreenContext.latest.value)
    }

    private val mail = ScreenSnapshot("com.example.mail", "Mail", "Dinner at 8", null)
    private val headsetButton = Intent(context, AssistantActivity::class.java).setAction(Intent.ACTION_VOICE_COMMAND)

    /** Open and drawn, as far as it can be here. */
    private fun open(overHome: Boolean = false): ActivityController<AssistantActivity> {
        val intent = AssistantActivity.intent(context).putExtra(AssistantActivity.EXTRA_OVER_HOME, overHome)
        val controller = build(intent).setup()
        controller.get().onEnterAnimationComplete()
        controller.windowFocusChanged(true)
        pass(1_000)
        return controller
    }

    private fun build(intent: Intent) =
        Robolectric.buildActivity(AssistantActivity::class.java, intent).also { opened += it }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
}

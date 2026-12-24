package com.vkpdeveloper.ftw.assistant

import android.app.Application
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.ai.AiMode
import com.vkpdeveloper.ftw.data.Prefs
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Dropped and replaced requests, against the pretend model that debug builds have. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AssistantViewModelTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val model by lazy { AssistantViewModel(context).apply { visible = true } }
    private val state get() = model.state.value

    @Before
    fun setUp() {
        Prefs(context).aiMode = AiMode.ON
        File(context.filesDir, "chat_demo").createNewFile()
    }

    @Test
    fun `a new request replaces the one being worked on`() {
        model.submit("what is your name")
        assertTrue(state.working)
        model.submit("tell me about titanoboa")
        assertEquals("tell me about titanoboa", state.heard)
        assertTrue("clearing up the old one doesn't end the new one", state.working)
        waitFor { !state.working }
        assertTrue(state.reply?.text.orEmpty(), state.reply?.text.orEmpty().contains("Titanoboa"))
    }

    @Test
    fun `a dropped request is never answered`() {
        model.submit("what is your name")
        model.cancel()
        assertFalse(state.working)
        runCatching { waitFor(1_500) { state.reply != null } }
        assertNull(state.reply)
        model.submit("what is your name")
        waitFor { !state.working }
        assertFalse(state.reply?.failed ?: true)
    }

    @Test
    fun `a question of the model's own opens the microphone for the answer`() {
        val scope = CoroutineScope(Job() + Dispatchers.Main.immediate)
        val voice = FakeVoice()
        val ear = FakeEar { voice.saying != null }
        val loop = AssistantLoop(ear, voice, model, OpenBar(), scope)
        model.loop = loop
        loop.listen()
        ear.hear("set an alarm")
        waitFor { voice.saying != null }
        assertEquals("What time should I set it for?", voice.saying)
        assertTrue(state.reply?.choices.orEmpty().isEmpty())
        voice.finish()
        assertTrue(ear.open && !ear.shortAnswer)
        scope.cancel()
    }

    @Test
    fun `music that is asked for isn't talked over`() {
        val player = MediaController(context, MediaSession(context, "player").sessionToken)
        shadowOf(player).setPackageName(context.packageName)
        shadowOf(player).setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY).build())
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(player)
        val scope = CoroutineScope(Job() + Dispatchers.Main.immediate)
        val voice = FakeVoice()
        val bar = OpenBar()
        val ear = FakeEar { voice.saying != null }
        val loop = AssistantLoop(ear, voice, model, bar, scope)
        model.loop = loop
        loop.listen()
        ear.hear("resume music")
        waitFor { !state.working }
        assertTrue("$state", state.reply?.completedAction == true)
        assertTrue("the player has the sound now", voice.said.isEmpty())
        assertEquals(listOf(true, false), bar.sound)

        loop.listen()
        ear.hear("next song")
        waitFor { !state.working }
        assertTrue("but a player that can't is explained", voice.said.single().endsWith("can't skip ahead right now."))
        scope.cancel()
    }

    /** The pretend model waits on real threads as well, so this can't only move the clock. */
    private fun waitFor(ms: Long = 10_000, done: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!done()) {
            check(System.currentTimeMillis() < end) { "still waiting: $state" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(5)
        }
    }
}

package com.vkpdeveloper.ftw.assistant

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.telephony.TelephonyManager
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.ai.AiMode
import com.vkpdeveloper.ftw.data.Prefs
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSpeechRecognizer
import org.robolectric.shadows.ShadowTextToSpeech

/** Talking to the real bar, with fingers on its real buttons. */
@RunWith(RobolectricTestRunner::class)
@Config(
    application = Application::class,
    sdk = [35],
    qualifiers = "w400dp-h800dp-port-notnight-xhdpi",
    shadows = [AssistantBarTalkTest.TalkingEngine::class],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantBarTalkTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val google = ComponentName("com.google.android.tts", "com.google.android.tts.Recognition")
    private lateinit var controller: ActivityController<AssistantActivity>
    private val bar get() = controller.get()

    @Before
    fun phone() {
        Prefs(context).aiMode = AiMode.ON
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        phoneWithMom(context)
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false)
        TalkingEngine.id = null
        val packages = shadowOf(context.packageManager)
        packages.addServiceIfNotPresent(google)
        packages.addIntentFilterForService(google, IntentFilter(RecognitionService.SERVICE_INTERFACE))
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)
    }

    @After
    fun close() {
        controller.close()
        pass(1_000)
    }

    @Test
    fun `a finger that lands on Cancel before the words end stops the call`() {
        upToAnnouncement()
        val cancel = requireNotNull(button("Cancel"))
        touch(MotionEvent.ACTION_DOWN, cancel)
        finishTalking()
        settle()
        assertNull("the finger is still on Cancel", calls())
        touch(MotionEvent.ACTION_UP, cancel)
        settle()
        assertNull(calls())
        assertNotNull(onScreen(), text("Okay, cancelled."))
    }

    @Test
    fun `a finger anywhere else only holds the call up while it is down`() {
        upToAnnouncement()
        val words = requireNotNull(text("Okay, calling Mom."))
        touch(MotionEvent.ACTION_DOWN, words)
        finishTalking()
        settle()
        assertNull(calls())
        val before = onScreen()
        touch(MotionEvent.ACTION_UP, words)
        settle()
        assertEquals(before + onScreen(), Intent.ACTION_CALL, calls()?.action)
    }

    @Test
    fun `Cancel beside the announcement isn't the main button`() {
        upToAnnouncement()
        val cancel = requireNotNull(button("Cancel"))
        val width = cancel.boundsInWindow.width
        assertTrue("$width", width > 0 && width < bar.window.decorView.width / 2)
    }

    @Test
    fun `TalkBack reads what the voice couldn't`() {
        withTalkBack()
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        open()
        hear("call mom")
        waitFor("the question") { text("Do you want me to call Mom?") != null }
        assertTrue("with the volume down", readByTalkBack())
    }

    @Test
    fun `TalkBack doesn't repeat what the voice said`() {
        withTalkBack()
        open()
        hear("call mom")
        waitFor("the question") { TalkingEngine.id != null && text("Do you want me to call Mom?") != null }
        assertFalse(readByTalkBack())
        finishTalking()
        settle()
        assertFalse("it was said", readByTalkBack())

        hear("yes")
        waitFor("the announcement") { TalkingEngine.id != null }
        audio.mode = AudioManager.MODE_RINGTONE
        finishTalking()
        settle()
        assertNotNull(onScreen(), node { "phone call" in it.words })
        assertTrue("why it stopped was never said", readByTalkBack())
        assertNull(calls())
    }

    @Test
    fun `the screen stays on for the whole talk, and not after it`() {
        open()
        assertTrue("listening", staysOn())
        hear("call mom")
        waitFor("the question") { TalkingEngine.id != null }
        assertTrue("asking", staysOn())
        finishTalking()
        assertTrue("listening for the answer", staysOn())
        hear("what time is it")
        waitFor("the time") { TalkingEngine.id != null }
        assertTrue("answering", staysOn())
        finishTalking()
        settle()
        assertFalse("an answer left on the screen: ${onScreen()}", staysOn())
    }

    @Test
    fun `a phone without speech recognition goes straight to typing`() {
        shadowOf(context.packageManager).removeService(google)
        shadowOf(context).denyPermissions(Manifest.permission.RECORD_AUDIO)
        open()
        assertNull("no notice about something that can never work", text("Speak again"))
        assertNotNull("a field to type in: ${onScreen()}", node { SemanticsActions.SetText in it.config })
        assertNull("and no pointless question about the microphone", shadowOf(bar).lastRequestedPermission)
    }

    @Test
    @Config(sdk = [28])
    fun `before Android 12 a ringing phone closes the microphone and stops the yes`() {
        open()
        hear("call mom")
        waitFor("the question") { TalkingEngine.id != null }
        finishTalking()
        assertNotNull(node { "Opening the microphone" in it.label })
        shadowOf(bar.getSystemService(TelephonyManager::class.java)).setCallState(TelephonyManager.CALL_STATE_RINGING)
        settle()
        assertNotNull("the microphone is closed", node { "Speak" in it.label })
        val question = requireNotNull(button("Call"))
        touch(MotionEvent.ACTION_DOWN, question)
        touch(MotionEvent.ACTION_UP, question)
        settle()
        assertNull("not even a tap calls over a ringing phone", calls())
        assertNotNull(onScreen(), node { "phone call" in it.words })
    }

    @Test
    fun `on Android 12 and later the sound tells that the phone rings`() {
        open()
        audio.mode = AudioManager.MODE_RINGTONE
        assertEquals(AssistantLoop.PhoneCall.RINGING, bar.call)
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        assertEquals(AssistantLoop.PhoneCall.TALKING, bar.call)
        audio.mode = AudioManager.MODE_NORMAL
        assertEquals(AssistantLoop.PhoneCall.NONE, bar.call)

        // On silent it never does, but with access the phone app still says so.
        val phone = shadowOf(context.getSystemService(TelephonyManager::class.java))
        phone.setCallState(TelephonyManager.CALL_STATE_RINGING)
        shadowOf(context).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        assertEquals(AssistantLoop.PhoneCall.NONE, bar.call)
        shadowOf(context).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        assertEquals(AssistantLoop.PhoneCall.RINGING, bar.call)
        phone.setCallState(TelephonyManager.CALL_STATE_IDLE)
    }

    private fun withTalkBack() =
        shadowOf(context.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(true)

    private fun staysOn(): Boolean {
        pass(50)
        return roots(bar.window.decorView).any { (it as View).keepScreenOn }
    }

    private fun readByTalkBack() = node { SemanticsProperties.LiveRegion in it.config } != null

    private fun open() {
        controller = Robolectric.buildActivity(AssistantActivity::class.java, AssistantActivity.intent(context))
        // Left to itself, AndroidX hands every test the application of the first one, and calls go out from there.
        ViewModelProvider(bar, ViewModelProvider.AndroidViewModelFactory(context))[AssistantViewModel::class.java]
        controller.setup()
        bar.onEnterAnimationComplete()
        controller.windowFocusChanged(true)
        // Left alone, each frame of the listening animation moves the clock on by itself.
        ShadowChoreographer.setPaused(true)
        pass(1_000)
        ShadowTextToSpeech.getLastTextToSpeechInstance().let { shadowOf(it).onInitListener.onInit(TextToSpeech.SUCCESS) }
    }

    private fun upToAnnouncement() {
        open()
        hear("call mom")
        waitFor("the question") { TalkingEngine.id != null }
        finishTalking()
        hear("yes")
        waitFor("the announcement") { TalkingEngine.id != null && button("Cancel") != null && text("Okay, calling Mom.") != null }
        settle()
        assertNull(calls())
    }

    private fun recognizer() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())

    private fun hear(words: String) {
        recognizer().triggerOnReadyForSpeech(Bundle())
        recognizer().triggerOnResults(
            Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(words)) }
        )
    }

    private fun finishTalking() {
        val id = requireNotNull(TalkingEngine.id)
        TalkingEngine.id = null
        shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).utteranceProgressListener.onDone(id)
        pass(500)
    }

    /** [on] must have come to rest: a card still sliding in is somewhere else by now. */
    private fun touch(action: Int, on: SemanticsNode) {
        val now = SystemClock.uptimeMillis()
        val at = on.boundsInWindow.also { check(!it.isEmpty) { "not on screen yet" } }.center
        val event = MotionEvent.obtain(now, now, action, at.x, at.y, 0)
        bar.dispatchTouchEvent(event)
        event.recycle()
        pass(50)
    }

    private fun button(label: String) = node { SemanticsActions.OnClick in it.config && it.words == label }

    private fun text(words: String) = node { it.words == words }

    private val SemanticsNode.words
        get() = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private val SemanticsNode.label
        get() = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()

    private fun node(which: (SemanticsNode) -> Boolean): SemanticsNode? = nodes().find(which)

    private fun onScreen(): String = nodes().map { it.words + it.label }.filter(String::isNotEmpty).toString()

    @OptIn(ExperimentalComposeUiApi::class)
    private fun nodes(): List<SemanticsNode> =
        roots(bar.window.decorView).flatMap {
            // Nothing is drawn here by itself, so nothing gets its place either.
            it.measureAndLayoutForTest()
            it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
        }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }).orEmpty()

    private fun calls(): Intent? =
        generateSequence { shadowOf(context).nextStartedActivity }.find { it.action == Intent.ACTION_CALL }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Long enough for a card to slide in or a call that slipped through to go out, too short to give up on a finger. */
    private fun settle() = repeat(40) {
        pass(20)
        Thread.sleep(5)
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "still waiting for $what: ${onScreen()}" }
            pass(1)
            Thread.sleep(5)
        }
    }

    /** Talks until the test says the words are over. */
    @Implements(TextToSpeech::class)
    class TalkingEngine : ShadowTextToSpeech() {
        @Implementation
        override fun speak(text: CharSequence, queueMode: Int, params: Bundle?, utteranceId: String?): Int {
            id = utteranceId
            utteranceProgressListener.onStart(utteranceId)
            return TextToSpeech.SUCCESS
        }

        @Implementation
        fun isSpeaking() = id != null

        companion object {
            var id: String? = null
        }
    }
}

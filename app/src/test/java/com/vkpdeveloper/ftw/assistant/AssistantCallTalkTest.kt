package com.vkpdeveloper.ftw.assistant

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.ai.AiMode
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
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
import org.robolectric.annotation.Config

/** "Call mom" with everything real except the microphone, the voice and the phone app. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AssistantCallTalkTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(Job() + Dispatchers.Main.immediate)
    private val voice = FakeVoice()
    private val ear = FakeEar { voice.saying != null }
    private val bar = OpenBar()
    private lateinit var model: AssistantViewModel
    private lateinit var loop: AssistantLoop

    @Before
    fun phone() {
        Prefs(context).aiMode = AiMode.ON
        Robolectric.setupContentProvider(Contacts::class.java, "com.android.contacts")
        shadowOf(context).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
        val dialer = ComponentName("com.android.dialer", "com.android.dialer.Dialer")
        shadowOf(context.packageManager).addActivityIfNotPresent(dialer)
        listOf(Intent.ACTION_CALL, Intent.ACTION_DIAL).forEach { action ->
            shadowOf(context.packageManager).addIntentFilterForActivity(
                dialer,
                IntentFilter(action).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("tel") },
            )
        }
        model = AssistantViewModel(context).apply { visible = true }
        loop = AssistantLoop(ear, voice, model, bar, scope)
        model.loop = loop
    }

    @After
    fun end() = scope.cancel()

    @Test
    fun `yes says the words, then calls, and says them once`() {
        yes()
        assertNull("not under the words", started())
        voice.finish()
        waitFor("the call") { !model.working }
        assertEquals(Intent.ACTION_CALL, started()?.action)
        pass(1_000)
        assertEquals(2, voice.said.size)
        assertNull(voice.saying)
    }

    @Test
    fun `Cancel while it says so means no call`() {
        yes()
        loop.tap(model::callOff)
        assertNull(voice.saying)
        assertFalse(model.working)
        settle()
        assertNull(started())
        assertEquals("Okay, cancelled.", model.state.value.reply?.text)
    }

    @Test
    fun `talking over it means no call, and it listens`() {
        yes()
        loop.listen()
        settle()
        assertNull(started())
        assertTrue(ear.open)
        assertFalse(model.working)
        ear.hear("call mom")
        waitFor("the question again") { voice.saying != null }
        assertTrue(model.state.value.reply?.asks == true)
    }

    @Test
    fun `leaving while it says so means no call`() {
        yes()
        model.visible = false
        loop.away()
        settle()
        assertNull(started())
    }

    @Test
    fun `a tap on Call calls at once, without a word`() {
        ask("call mom")
        val id = requireNotNull(model.state.value.reply).choices.single().id
        loop.tap { model.confirm(id) }
        waitFor("the call") { !model.working }
        assertEquals(Intent.ACTION_CALL, started()?.action)
        assertEquals("only the question", 1, voice.said.size)
    }

    @Test
    fun `a voice that never finishes doesn't hold the call up for good`() {
        yes()
        pass(7_000)
        waitFor("the call") { !model.working }
        assertEquals(Intent.ACTION_CALL, started()?.action)
        assertFalse(model.state.value.reply?.failed ?: true)
    }

    @Test
    fun `without phone access it asks aloud about the dialer, with the access on offer`() {
        shadowOf(context).denyPermissions(Manifest.permission.CALL_PHONE)
        ask("call mom")
        assertEquals(Capability.CALL_PHONE, model.state.value.reply?.blocked?.capability)
        assertTrue(requireNotNull(voice.saying).endsWith("open the dialer instead?"))
        voice.finish()
        assertTrue("it listens for the answer", ear.open)
        assertNotNull("the access is still on offer", model.state.value.reply?.blocked)

        ear.hear("yes")
        waitFor("the dialer") { !model.working }
        assertEquals(Intent.ACTION_DIAL, started()?.action)
        assertNull("the dialer would cut the words off", voice.saying)
        coveredByAnotherApp()
        assertEquals(1, bar.closed)
    }

    private fun ask(request: String) {
        loop.listen()
        ear.hear(request)
        waitFor("the question") { voice.saying != null }
        assertTrue(model.state.value.reply?.asks == true)
        assertNull(started())
    }

    private fun coveredByAnotherApp() {
        bar.present = false
        model.visible = false
        loop.away()
        pass(2_500)
    }

    /** Yes to calling Mom, up to the words before the call. */
    private fun yes() {
        ask("call mom")
        voice.finish()
        ear.hear("yes")
        waitFor("the announcement") { loop.announcing && voice.saying == "Okay, calling Mom." }
    }

    private fun started(): Intent? = shadowOf(context).nextStartedActivity

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Long enough for a call that slipped through to go out. */
    private fun settle() = repeat(40) {
        pass(20)
        Thread.sleep(5)
    }

    /** Contacts are read on another thread, so this can't only move the clock. */
    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "still waiting for $what: ${model.state.value}" }
            pass(1)
            Thread.sleep(5)
        }
    }

    class Contacts : ContentProvider() {
        private val mom = mapOf(
            Phone.CONTACT_ID to 1L, Phone.DISPLAY_NAME to "Mom", Phone.NUMBER to "98765 43210", Phone.TYPE to Phone.TYPE_MOBILE,
        )

        override fun onCreate() = true

        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
            val columns = requireNotNull(projection)
            return MatrixCursor(columns).apply { addRow(columns.map { mom[it] }) }
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }
}

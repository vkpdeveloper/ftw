package com.vkpdeveloper.ftw.assistant

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.AlarmManager
import android.app.Instrumentation
import android.app.NotificationManager
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect

import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolExecutor
import com.vkpdeveloper.ftw.chatgpt.tools.ClockTools
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.isDefaultLauncher
import com.vkpdeveloper.ftw.helper.isFtwDefault
import com.vkpdeveloper.ftw.link.LinkDevice
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import java.util.Calendar
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Run on an isolated emulator. No ChatGPT credentials or live model calls are needed. */
@RunWith(AndroidJUnit4::class)
class AssistantAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefs = Prefs(context)
    /** What the user says, one line per time the microphone opens; see ScriptedSpeech. */
    private val script = java.io.File(context.filesDir, "assistant_voice_demo")
    private var activity: Activity? = null
    private var originalHome = ""

    @Before
    fun prepare() {
        assumeTrue(
            "These tests change the default launcher on an isolated emulator",
            shell("getprop ro.kernel.qemu").trim() == "1",
        )
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        originalHome =
            shell(
                    "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"
                )
                .lineSequence()
                .last { it.contains('/') }
                .trim()
        shell(
            "cmd package set-home-activity ${context.packageName}/com.vkpdeveloper.ftw.MainActivity"
        )
        await { context.isDefaultLauncher() }
        shell("pm grant ${context.packageName} android.permission.RECORD_AUDIO")
        prefs.chatGptEnabled = true
        // Nobody speaks unless a test says so, and no stand-in account answers.
        script.writeText("")
        java.io.File(context.filesDir, "chat_demo").delete()
        instrumentation.uiAutomation.serviceInfo =
            instrumentation.uiAutomation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
        shell("am start -W -a android.intent.action.SHOW_ALARMS")
        await { nodes().any { it.packageName?.toString() == "com.google.android.deskclock" } }
        activity = instrumentation.startActivitySync(AssistantActivity.intent(context))
    }

    @After
    fun cleanUp() {
        if (originalHome.isBlank()) return
        script.delete()
        instrumentation.runOnMainSync {
            if (prefs.deepModeActive) DeepModeManager.endNow(context)
            activity?.finish()
        }
        if (originalHome.isNotBlank()) shell("cmd package set-home-activity $originalHome")
    }

    @Test
    fun homeRoleIsAuthoritativeEvenWhenHomeIntentCannotBeResolved() {
        val withoutResolver =
            object : ContextWrapper(context) {
                override fun getPackageManager(): PackageManager =
                    error("Home intent resolution must not override the Home role")
            }
        assertTrue(withoutResolver.isDefaultLauncher())
        assertTrue(isFtwDefault(withoutResolver))
        shell(
            "cmd package set-home-activity com.google.android.apps.nexuslauncher/.NexusLauncherActivity"
        )
        await { !withoutResolver.isDefaultLauncher() }
        assertFalse(isFtwDefault(withoutResolver))
    }

    @Test
    fun returningFromAssistantLaunchedAppKeepsHomeDefaultState() = runBlocking {
        val firstOpen = prefs.firstOpen
        val firstOpenTime = prefs.firstOpenTime
        val hideSetDefault = prefs.hideSetDefaultLauncher
        var home: MainActivity? = null
        try {
            prefs.firstOpen = false
            prefs.firstOpenTime = System.currentTimeMillis()
            prefs.hideSetDefaultLauncher = false
            instrumentation.runOnMainSync { activity!!.finish() }
            home =
                instrumentation.startActivitySync(
                    Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ) as MainActivity
            for (returnKey in listOf("KEYCODE_BACK", "KEYCODE_HOME")) {
                await {
                    instrumentation.runOnMainSync {
                        home =
                            ActivityLifecycleMonitorRegistry.getInstance()
                                .getActivitiesInStage(Stage.RESUMED)
                                .filterIsInstance<MainActivity>()
                                .singleOrNull()
                    }
                    home != null
                }
                activity = instrumentation.startActivitySync(AssistantActivity.intent(context))
                await { activity!!.hasWindowFocus() }
                val result =
                    ChatGptToolExecutor(context) { context.isDefaultLauncher() }
                        .execute(
                            "open_app",
                            JSONObject().put("query", "Clock").put("profile", JSONObject.NULL),
                            userApproved = true,
                        )
                assertTrue(result.getBoolean("ok"))
                await {
                    nodes().any { it.packageName?.toString() == "com.google.android.deskclock" }
                }
                await { activity!!.isDestroyed }
                shell("input keyevent $returnKey")
                var homeDefault = false
                await {
                    instrumentation.runOnMainSync {
                        home =
                            ActivityLifecycleMonitorRegistry.getInstance()
                                .getActivitiesInStage(Stage.RESUMED)
                                .filterIsInstance<MainActivity>()
                                .singleOrNull()
                        homeDefault =
                            home?.let {
                                ViewModelProvider(it)[MainViewModel::class.java]
                                    .isFtwDefault
                                    .value == true
                            } == true
                    }
                    homeDefault
                }
                assertTrue(context.isDefaultLauncher())
                assertFalse(
                    nodes().any {
                        it.text?.toString() == context.getString(R.string.set_as_default_launcher_u)
                    }
                )
            }
        } finally {
            instrumentation.runOnMainSync { home?.finish() }
            prefs.firstOpen = firstOpen
            prefs.firstOpenTime = firstOpenTime
            prefs.hideSetDefaultLauncher = hideSetDefault
        }
    }

    @Test
    fun clockIntentsUseExternalClockAndReportOnlyHandoff() {
        val captured = mutableListOf<Intent>()
        val monitor =
            object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                    if (
                        intent.action == AlarmClock.ACTION_SET_ALARM ||
                            intent.action == AlarmClock.ACTION_SET_TIMER
                    ) {
                        captured += Intent(intent)
                        return Instrumentation.ActivityResult(Activity.RESULT_OK, null)
                    }
                    return null
                }
            }
        instrumentation.addMonitor(monitor)
        try {
            instrumentation.runOnMainSync {
                val alarm =
                    ClockTools.execute(
                        activity!!,
                        "set_alarm",
                        JSONObject("{\"hour\":5,\"minute\":15,\"label\":\"Wake up\"}"),
                    )
                val timer =
                    ClockTools.execute(
                        activity!!,
                        "start_timer",
                        JSONObject("{\"seconds\":600,\"label\":null}"),
                    )
                assertEquals("handed_off", alarm.getString("status"))
                assertEquals("handed_off", timer.getString("status"))
            }
            assertEquals(2, captured.size)
            assertEquals(AlarmClock.ACTION_SET_ALARM, captured[0].action)
            assertEquals(5, captured[0].getIntExtra(AlarmClock.EXTRA_HOUR, -1))
            assertEquals(15, captured[0].getIntExtra(AlarmClock.EXTRA_MINUTES, -1))
            assertEquals("Wake up", captured[0].getStringExtra(AlarmClock.EXTRA_MESSAGE))
            assertTrue(captured[0].getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false))
            assertEquals(AlarmClock.ACTION_SET_TIMER, captured[1].action)
            assertEquals(600, captured[1].getIntExtra(AlarmClock.EXTRA_LENGTH, -1))
            assertTrue(captured[1].getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false))
            assertNull(captured[1].component)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun dismissedAssistantCannotDispatchAClockAction() = runBlocking {
        val output =
            ChatGptToolExecutor(context) { false }
                .execute(
                    "set_alarm",
                    JSONObject("{\"hour\":5,\"minute\":0,\"label\":null}"),
                    userApproved = true,
                )
        assertFalse(output.getBoolean("ok"))
        assertEquals("assistant_closed", output.getJSONObject("error").getString("code"))
    }

    @Test
    fun clockAppCreatesTheRequestedAlarm() {
        openAssistantOverChrome()
        val expected =
            Calendar.getInstance()
                .apply {
                    set(Calendar.HOUR_OF_DAY, 23)
                    set(Calendar.MINUTE, 59)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                    if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_MONTH, 1)
                }
                .timeInMillis
        instrumentation.runOnMainSync {
            ClockTools.execute(
                activity!!,
                "set_alarm",
                JSONObject("{\"hour\":23,\"minute\":59,\"label\":\"FTW assistant emulator test\"}"),
            )
        }
        val alarms = context.getSystemService(AlarmManager::class.java)
        await { alarms.nextAlarmClock?.triggerTime == expected }
        assertClockStayedInBackground()
    }

    @Test
    fun deepModeDoesNotClaimSuccessWithoutDndAccess() {
        shell("cmd notification disallow_dnd ${context.packageName}")
        prefs.deepModeActive = false
        instrumentation.runOnMainSync { assertFalse(DeepModeManager.enable(activity!!, "Test", 25)) }
        assertFalse(prefs.deepModeActive)
    }

    @Test
    fun deepModeCommandStartsAndEndsFtwFocus() = runBlocking {
        shell("cmd notification allow_dnd ${context.packageName}")
        val executor = ChatGptToolExecutor(context) { context.isDefaultLauncher() }
        val on =
            executor.execute(
                "set_deep_mode",
                JSONObject("""{"active":true,"goal":null,"minutes":null,"description":null}"""),
                userApproved = true,
            )
        assertTrue(on.toString(), on.getBoolean("ok"))
        assertTrue(prefs.deepModeActive)
        val notifications = context.getSystemService(NotificationManager::class.java)
        await {
            notifications.currentInterruptionFilter ==
                NotificationManager.INTERRUPTION_FILTER_PRIORITY
        }
        val off =
            executor.execute(
                "set_deep_mode",
                JSONObject("""{"active":false,"goal":null,"minutes":null,"description":null}"""),
                userApproved = true,
            )
        assertTrue(off.toString(), off.getBoolean("ok"))
        assertFalse(prefs.deepModeActive)
        await {
            notifications.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL
        }
    }

    @Test
    fun clockAppStartsTheRequestedTimer() {
        openAssistantOverChrome()
        val label = "FTW timer ${SystemClock.uptimeMillis()}"
        instrumentation.runOnMainSync {
            ClockTools.execute(
                activity!!,
                "start_timer",
                JSONObject().put("seconds", 7200).put("label", label),
            )
        }
        assertClockStayedInBackground()
        // FTW is now in the background. Open Clock from the test driver to inspect the timer.
        shell("am start -W -a android.intent.action.SHOW_TIMERS")
        await { nodes().any { it.packageName?.toString() == "com.google.android.deskclock" } }
        await {
            val visible = nodes()
            if (visible.any { it.text?.toString() == label }) true
            else {
                visible
                    .filter {
                        it.isScrollable && it.className?.toString()?.contains("ViewPager") != true
                    }
                    .forEach {
                        it.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    }
                false
            }
        }
        await {
            nodes().any {
                it.contentDescription?.toString()?.contains("pause", ignoreCase = true) == true
            }
        }
    }

    @Test
    fun appLaunchUsesInstalledNameAndCannotBypassDismissal() = runBlocking {
        val args = JSONObject().put("query", "Clock").put("profile", JSONObject.NULL)
        val executor = ChatGptToolExecutor(context) { context.isDefaultLauncher() }
        run {
            val dismissed =
                ChatGptToolExecutor(context) { false }
                    .execute("open_app", args, userApproved = true)
            assertEquals("assistant_closed", dismissed.getJSONObject("error").getString("code"))
            val missing =
                executor.execute(
                    "open_app",
                    JSONObject().put("query", "No such app 93741").put("profile", JSONObject.NULL),
                    userApproved = true,
                )
            assertEquals("app_not_found", missing.getJSONObject("error").getString("code"))
            val opened = executor.execute("open_app", args, userApproved = true)
            assertTrue(opened.getBoolean("ok"))
            assertEquals(
                "com.google.android.deskclock",
                opened.getJSONObject("data").getString("package"),
            )
            await { nodes().any { it.packageName?.toString() == "com.google.android.deskclock" } }
        }
    }

    @Test
    fun localCommandsRunThroughViewModelWithoutAnAiAccount() {
        lateinit var model: AssistantViewModel
        instrumentation.runOnMainSync {
            model =
                ViewModelProvider(activity!! as AssistantActivity)[AssistantViewModel::class.java]
        }
        await { model.visible && !model.state.value.checkingAccount }
        assertFalse("Emulator must not have a connected AI account", model.state.value.connected)
        instrumentation.runOnMainSync { model.submit("play next song") }
        await { !model.state.value.working && model.state.value.reply != null }
        val reply = model.state.value.reply!!
        assertTrue(
            "Native media outcome, not an AI login gate: ${reply.text}",
            reply.completedAction,
        )
        assertFalse(reply.text.contains("ChatGPT"))
    }

    @Test
    fun fuzzyAppChoiceIsNativeAndConsumedOnce() = runBlocking {
        val tools = AssistantTools(context) { true }
        val output =
            tools.execute(
                "open_app",
                JSONObject().put("query", WEAK_APP_NAME).put("profile", JSONObject.NULL),
            )
        assertTrue(output.toString(), output.getBoolean("ok"))
        val data = output.getJSONObject("data")
        assertTrue(data.getBoolean("confirmation"))
        val id = data.getJSONArray("choices").getJSONObject(0).getString("id")
        tools.clearPending()
        assertEquals("expired_choice", tools.confirm(id).getJSONObject("error").getString("code"))
        val denied =
            AssistantTools(context) { false }
                .execute(
                    "open_app",
                    JSONObject().put("query", "Clock").put("profile", JSONObject.NULL),
                )
        assertEquals("assistant_closed", denied.getJSONObject("error").getString("code"))
        val opened =
            tools.execute(
                "open_app",
                JSONObject().put("query", "Chorme").put("profile", JSONObject.NULL),
            )
        assertEquals("com.android.chrome", opened.getJSONObject("data").getString("package"))
    }

    @Test
    fun weakAppMatchShowsChoicesInCompactUiWithoutAi() {
        val model = speak("open $WEAK_APP_NAME")
        await { model.state.value.reply?.choices?.isNotEmpty() == true }
        await { nodes().any { it.text?.toString() == "Cancel" } }
        // Long enough for the microphone to open for an answer and give up on it.
        SystemClock.sleep(8500)
        assertFalse("Confirmation must remain open until answered", activity!!.isFinishing)
        val label = nodes().first { it.text?.toString() == "Cancel" }
        // The words sit inside the button, and only the button can be clicked.
        val button = generateSequence(label) { it.parent }.first { it.isClickable }
        assertTrue(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        await { model.state.value.reply?.text?.contains("cancelled", ignoreCase = true) == true }
        assertTrue(model.state.value.reply!!.choices.isEmpty())
    }

    @Test
    fun yesToTheSpokenQuestionStartsTheCall() {
        withContacts("Shubha FTWTest" to "+12025550131") {
            capturing(Intent.ACTION_CALL, Intent.ACTION_DIAL) { calls ->
                val model = speak("okay call Shubha FTWTest", "yes")
                await { model.state.value.reply?.question == true }
                assertTrue(calls.isEmpty())
                await { calls.isNotEmpty() }
                assertEquals(Intent.ACTION_CALL, calls.single().action)
                assertEquals("+12025550131", calls.single().data?.schemeSpecificPart)
            }
        }
    }

    @Test
    fun yesToWhichPersonCallsNobody() {
        withContacts("Shubha FTWTest Rao" to "+12025550131", "Shubha FTWTest Sen" to "+12025550132") {
            capturing(Intent.ACTION_CALL, Intent.ACTION_DIAL) { calls ->
                val model = speak("call Shubha FTWTest", "yes")
                await { model.state.value.reply?.choices?.size == 2 }
                await { model.state.value.heard.equals("yes", ignoreCase = true) && !model.state.value.working }
                assertEquals(2, model.state.value.reply!!.choices.size)
                assertTrue(calls.isEmpty())
            }
        }
    }

    @Test
    fun stopEndsFindMyPhoneAndLeavesTheClockAlone() {
        capturing(AlarmClock.ACTION_DISMISS_ALARM, AlarmClock.ACTION_DISMISS_TIMER) { asked ->
            instrumentation.runOnMainSync { LinkDevice.ring(context, true, "Test computer") }
            try {
                assertTrue(LinkDevice.ringing)
                val model = speak("stop")
                await { !LinkDevice.ringing }
                await { model.state.value.reply?.text == "Okay, it's off." }
                assertTrue(asked.isEmpty())
            } finally {
                instrumentation.runOnMainSync { LinkDevice.stopRing(context) }
            }
        }
    }

    @Test
    fun localTaskCreationWritesOneTaskAndReportsItsReceipt() = runBlocking {
        val tools = AssistantTools(context) { true }
        val session =
            AssistantSession(
                { error("No model call") },
                tools::confirm,
                tools::clearPending,
                execute = tools::execute,
            )
        val repo = com.vkpdeveloper.ftw.tasks.TasksRepository(context)
        val date = com.vkpdeveloper.ftw.tasks.TaskDay.today()
        val text = "FTW local task test ${SystemClock.uptimeMillis()}"
        val before = repo.tasksOn(date).map { it.id }.toSet()
        try {
            val reply = session.respond("add task $text", "unused", "low", "now", { false })
            assertEquals("Added 1 task.", reply.text)
            val added = repo.tasksOn(date).filter { it.id !in before }
            assertEquals(text, added.single().text)
        } finally {
            repo
                .tasksOn(date)
                .filter { it.id !in before && it.text == text }
                .forEach { repo.delete(it.id, date) }
        }
    }

    @Test
    fun usbDebuggingOpensSettingsWithoutChangingAnySetting() = runBlocking {
        val captured = mutableListOf<Intent>()
        val wrapper =
            object : ContextWrapper(context) {
                override fun startActivity(intent: Intent) {
                    captured += Intent(intent)
                }
            }
        val output =
            AssistantTools(wrapper) { true }
                .execute("open_settings", JSONObject().put("page", "developer"))
        assertTrue(output.toString(), output.getBoolean("ok"))
        assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, captured.single().action)
        assertTrue(captured.single().extras == null || captured.single().extras!!.isEmpty)
    }

    @Test
    fun mediaCommandsReachTheActiveSessionAndRespectAdvertisedActions() = runBlocking {
        shell(
            "cmd notification allow_listener ${context.packageName}/com.vkpdeveloper.ftw.finance.MoneyLogNotificationListenerService"
        )
        val received = java.util.concurrent.CopyOnWriteArrayList<String>()
        lateinit var session: android.media.session.MediaSession
        instrumentation.runOnMainSync {
            session = android.media.session.MediaSession(context, "FTW assistant test")
            session.setCallback(
                object : android.media.session.MediaSession.Callback() {
                    override fun onPlay() {
                        received += "play"
                    }

                    override fun onPause() {
                        received += "pause"
                    }

                    override fun onSkipToNext() {
                        received += "next"
                    }

                    override fun onSkipToPrevious() {
                        received += "previous"
                    }
                }
            )
            session.setPlaybackState(
                android.media.session.PlaybackState.Builder()
                    .setState(android.media.session.PlaybackState.STATE_PLAYING, 0, 1f)
                    .setActions(
                        android.media.session.PlaybackState.ACTION_PLAY or
                            android.media.session.PlaybackState.ACTION_PAUSE or
                            android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT or
                            android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    )
                    .build()
            )
            session.isActive = true
        }
        try {
            val manager =
                context.getSystemService(android.media.session.MediaSessionManager::class.java)
            val listener =
                android.content.ComponentName(
                    context,
                    com.vkpdeveloper.ftw.finance.MoneyLogNotificationListenerService::class.java,
                )
            await {
                manager.getActiveSessions(listener).any { it.packageName == context.packageName }
            }
            val tools = AssistantTools(context) { true }
            for (action in listOf("next", "previous", "pause", "play")) {
                val output = tools.execute("control_media", JSONObject().put("action", action))
                assertTrue(output.toString(), output.getBoolean("ok"))
                await { action in received }
            }
            instrumentation.runOnMainSync {
                session.setPlaybackState(
                    android.media.session.PlaybackState.Builder()
                        .setState(android.media.session.PlaybackState.STATE_PLAYING, 0, 1f)
                        .setActions(android.media.session.PlaybackState.ACTION_PAUSE)
                        .build()
                )
            }
            val unsupported = tools.execute("control_media", JSONObject().put("action", "next"))
            assertEquals("media_unsupported", unsupported.getJSONObject("error").getString("code"))
            assertEquals(listOf("next", "previous", "pause", "play"), received.toList())
        } finally {
            instrumentation.runOnMainSync { session.release() }
            shell(
                "cmd notification disallow_listener ${context.packageName}/com.vkpdeveloper.ftw.finance.MoneyLogNotificationListenerService"
            )
        }
    }

    @Test
    fun fuzzyContactUsesSavedNumberAndRevalidatesBeforeConfirmation() {
        val captured = mutableListOf<Intent>()
        val wrapper =
            object : ContextWrapper(context) {
                override fun startActivity(intent: Intent) {
                    captured += Intent(intent)
                }
            }
        val tools = AssistantTools(wrapper) { true }
        withContacts("Shubha Banerjee FTWTest" to "+12025550131") {
            val question =
                tools.execute("call_contact", JSONObject().put("query", "Shubho Bannergi FTWTest"))
            assertTrue(question.toString(), question.getBoolean("ok"))
            val choices = question.getJSONObject("data").getJSONArray("choices")
            assertEquals(1, choices.length())
            assertTrue("Nobody has said yes yet", captured.isEmpty())
            val called = tools.confirm(choices.getJSONObject(0).getString("id"))
            assertTrue(called.toString(), called.getBoolean("ok"))
            assertEquals("+12025550131", captured.single().data?.schemeSpecificPart)
            assertEquals(Intent.ACTION_CALL, captured.single().action)
        }
        captured.clear()
        lateinit var id: String
        withContacts(
            "Shubha Banerjee FTWTest" to "+12025550131",
            "Shubha Banerjee FTWTest" to "+12025550132",
        ) {
            val ambiguous =
                tools.execute("call_contact", JSONObject().put("query", "Shubha Banerjee FTWTest"))
            val choices = ambiguous.getJSONObject("data").getJSONArray("choices")
            assertEquals(2, choices.length())
            id = choices.getJSONObject(0).getString("id")
        }
        withContacts {
            assertEquals(
                "contact_changed",
                tools.confirm(id).getJSONObject("error").getString("code"),
            )
        }
        assertTrue(captured.isEmpty())
    }

    /** Saves [people] (name to number) while [act] runs, with leave to read contacts and to call. */
    private fun withContacts(vararg people: Pair<String, String>, act: suspend () -> Unit) {
        val readContacts = "android.permission.READ_CONTACTS"
        shell("pm grant ${context.packageName} $readContacts")
        shell("pm grant ${context.packageName} android.permission.CALL_PHONE")
        val resolver = context.contentResolver
        val inserted = mutableListOf<android.net.Uri>()
        fun <T> asShell(edit: () -> T): T {
            instrumentation.uiAutomation.adoptShellPermissionIdentity(
                "android.permission.WRITE_CONTACTS",
                readContacts,
            )
            try {
                return edit()
            } finally {
                instrumentation.uiAutomation.dropShellPermissionIdentity()
            }
        }
        try {
            asShell { people.forEach { (name, number) -> inserted += addContact(name, number) } }
            runBlocking { act() }
        } finally {
            asShell { inserted.forEach { resolver.delete(it, null, null) } }
            com.vkpdeveloper.ftw.helper.ContactsHelper.clearCache()
        }
    }

    private fun addContact(name: String, number: String): android.net.Uri {
        val resolver = context.contentResolver
        val dataUri = android.provider.ContactsContract.Data.CONTENT_URI
        val uri =
            resolver.insert(
                android.provider.ContactsContract.RawContacts.CONTENT_URI,
                android.content.ContentValues().apply {
                    putNull(android.provider.ContactsContract.RawContacts.ACCOUNT_NAME)
                    putNull(android.provider.ContactsContract.RawContacts.ACCOUNT_TYPE)
                },
            )!!
        val id = android.content.ContentUris.parseId(uri)
        resolver.insert(
            dataUri,
            android.content.ContentValues().apply {
                put(android.provider.ContactsContract.Data.RAW_CONTACT_ID, id)
                put(
                    android.provider.ContactsContract.Data.MIMETYPE,
                    android.provider.ContactsContract.CommonDataKinds.StructuredName
                        .CONTENT_ITEM_TYPE,
                )
                put(
                    android.provider.ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME,
                    name,
                )
            },
        )
        resolver.insert(
            dataUri,
            android.content.ContentValues().apply {
                put(android.provider.ContactsContract.Data.RAW_CONTACT_ID, id)
                put(
                    android.provider.ContactsContract.Data.MIMETYPE,
                    android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
                )
                put(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER, number)
            },
        )
        return uri
    }

    /** Collects what this app starts with one of [actions], and lets none of it out. */
    private fun capturing(vararg actions: String, act: (List<Intent>) -> Unit) {
        val started = java.util.concurrent.CopyOnWriteArrayList<Intent>()
        val monitor =
            object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                    if (intent.action !in actions) return null
                    started += Intent(intent)
                    return Instrumentation.ActivityResult(Activity.RESULT_OK, null)
                }
            }
        instrumentation.addMonitor(monitor)
        try {
            act(started)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    /** Opens the bar afresh and says [lines] to it, one each time it listens. */
    private fun speak(vararg lines: String): AssistantViewModel {
        instrumentation.runOnMainSync { activity!!.finish() }
        await { activity!!.isDestroyed }
        script.writeText(lines.joinToString("\n", postfix = "\n"))
        activity = instrumentation.startActivitySync(AssistantActivity.intent(context))
        lateinit var model: AssistantViewModel
        instrumentation.runOnMainSync {
            model =
                ViewModelProvider(activity!! as AssistantActivity)[AssistantViewModel::class.java]
        }
        return model
    }

    private fun openAssistantOverChrome() {
        context.startActivity(
            context.packageManager.getLaunchIntentForPackage("com.android.chrome")!!
        )
        await { nodes().any { it.packageName?.toString() == "com.android.chrome" } }
        await { activity!!.isDestroyed }
        activity = instrumentation.startActivitySync(AssistantActivity.intent(context))
        await { barIsUp() }
    }

    @Test
    fun appAliasesResolveLocallyAndAmbiguousNamesDoNotLaunch() = runBlocking {
        val clock = "com.google.android.deskclock"
        val chrome = "com.android.chrome"
        val originals = listOf(clock, chrome).associateWith { AppAliasController.aliasesFor(it) }
        try {
            AppAliasController.setAliases(context, prefs, clock, listOf("my shortcut"))
            AppAliasController.setAliases(
                context,
                prefs,
                chrome,
                listOf("my shortcut", "my browser"),
            )
            AppIndex.apps(context)
            await { AppIndex.snapshot().count { "myshortcut" in it.aliasesCompact } == 2 }
            val executor = ChatGptToolExecutor(context) { context.isDefaultLauncher() }
            val ambiguous =
                executor.execute(
                    "open_app",
                    JSONObject().put("query", "my shortcut").put("profile", JSONObject.NULL),
                    userApproved = true,
                )
            assertEquals("app_ambiguous", ambiguous.getJSONObject("error").getString("code"))
            assertTrue(activity!!.hasWindowFocus())
            val opened =
                executor.execute(
                    "open_app",
                    JSONObject().put("query", "my browser").put("profile", "personal"),
                    userApproved = true,
                )
            assertTrue(opened.getBoolean("ok"))
            assertEquals(chrome, opened.getJSONObject("data").getString("package"))
            await { nodes().any { it.packageName?.toString() == chrome } }
        } finally {
            originals.forEach { (pkg, aliases) ->
                AppAliasController.setAliases(context, prefs, pkg, aliases)
            }
        }
    }

    private fun assertClockStayedInBackground() {
        await { barIsUp() }
        assertFalse(nodes().any { it.packageName?.toString() == "com.google.android.deskclock" })
        instrumentation.runOnMainSync { activity!!.finish() }
        await { nodes().any { it.packageName?.toString() == "com.android.chrome" } }
        assertFalse(nodes().any { it.packageName?.toString() == "com.google.android.deskclock" })
    }

    @Test
    fun automaticDismissalReturnsToHomeAndLeavesNoAssistantTask() = runBlocking {
        val repo = com.vkpdeveloper.ftw.tasks.TasksRepository(context)
        val day = com.vkpdeveloper.ftw.tasks.TaskDay.today()
        val label = "FTW dismissal test ${SystemClock.uptimeMillis()}"
        val before = repo.tasksOn(day).map { it.id }.toSet()
        val firstOpen = prefs.firstOpen
        val firstOpenTime = prefs.firstOpenTime
        try {
            prefs.firstOpen = false
            prefs.firstOpenTime = System.currentTimeMillis()
            instrumentation.runOnMainSync { activity!!.finish() }
            shell("input keyevent KEYCODE_HOME")
            await {
                var home = false
                instrumentation.runOnMainSync {
                    home =
                        ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(Stage.RESUMED)
                            .any { it is MainActivity }
                }
                home
            }
            val model = speak("add task $label")
            val taskId = activity!!.taskId
            await { model.state.value.reply?.completedAction == true }
            assertFalse(model.state.value.reply!!.failed)
            await { activity!!.isDestroyed }
            await {
                var home = false
                instrumentation.runOnMainSync {
                    home =
                        ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(Stage.RESUMED)
                            .any { it is MainActivity }
                }
                home
            }
            val tasks = context.getSystemService(android.app.ActivityManager::class.java).appTasks
            assertFalse(
                "The transient assistant task must be removed",
                tasks.any { it.taskInfo.taskId == taskId },
            )
            assertTrue(context.isDefaultLauncher())
        } finally {
            prefs.firstOpen = firstOpen
            prefs.firstOpenTime = firstOpenTime
            repo
                .tasksOn(day)
                .filter { it.id !in before && it.text == label }
                .forEach { repo.delete(it.id, day) }
        }
    }

    @Test
    fun overlayAndChatUseTheSameMemoryFile() = runBlocking {
        val directory =
            java.io
                .File(context.cacheDir, "assistant-memory-test-${SystemClock.uptimeMillis()}")
                .apply { mkdirs() }
        val isolated =
            object : ContextWrapper(context) {
                override fun getApplicationContext() = this

                override fun getFilesDir() = directory

                override fun getSharedPreferences(name: String, mode: Int) =
                    super.getSharedPreferences("assistant-memory-test", mode)
            }
        // Memories only reach a prompt while AI is on, and this copy of the settings starts empty.
        com.vkpdeveloper.ftw.data.Prefs(isolated).aiMode = com.vkpdeveloper.ftw.ai.AiMode.ON
        val memories = com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository(isolated)
        val chat = ChatGptToolExecutor(isolated)
        val tools = AssistantTools(isolated) { true }
        val completed =
            com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent.Completed("memory-test", 1, 1)
        try {
            val args =
                JSONObject()
                    .put("key", "cat_name")
                    .put("question", "What is my cat's name?")
                    .put("answer", "Mishti")
            assertTrue(chat.execute("remember_memory", args).getBoolean("ok"))
            val chatRevision = memories.revision
            var rounds = 0
            val session =
                AssistantSession(
                    { request ->
                        assertTrue(request.instructions.contains("Mishti"))
                        if (++rounds == 1)
                            kotlinx.coroutines.flow.flowOf(
                                com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent.ToolCall(
                                    "remember-cat",
                                    "remember_memory",
                                    args.put("answer", "Nori").toString(),
                                ),
                                completed,
                            )
                        else
                            kotlinx.coroutines.flow.flowOf(
                                com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent.TextDelta(
                                    "Hello, Nori."
                                ),
                                completed,
                            )
                    },
                    memoryContext = memories::promptContext,
                    execute = tools::execute,
                )
            assertEquals(
                "Hello, Nori. Saved to memory.",
                session
                    .respond("My cat is now called Nori. Say hello.", "unused", "low", "now")
                    .text,
            )
            val recalled =
                chat
                    .execute("recall_memories", JSONObject().put("query", "cat").put("limit", 5))
                    .getJSONObject("data")
                    .getJSONArray("memories")
            assertEquals(1, recalled.length())
            assertEquals("Nori", recalled.getJSONObject(0).getString("answer"))
            assertTrue(
                "An overlay save invalidates chat's memory context",
                memories.revision > chatRevision,
            )
            assertTrue(memories.promptContext().contains("Nori"))
            assertFalse(memories.promptContext().contains("Mishti"))
            assertTrue(
                tools.execute("forget_memory", JSONObject().put("key", "cat_name")).getBoolean("ok")
            )
            assertEquals(0, memories.recall(null, 20).size)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureAssistant") != "true") return
        // The main queue can be idle between frames of the short reveal/retraction animation.
        SystemClock.sleep(300)
        instrumentation.waitForIdleSync()
        val screenshot = instrumentation.uiAutomation.takeScreenshot()
        java.io.File(context.cacheDir, name).outputStream().use {
            screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        screenshot.recycle()
    }

    private fun barIsUp() =
        nodes().any { it.packageName?.toString() == context.packageName && it.isClickable }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            found += node
            repeat(node.childCount) { node.getChild(it)?.let(::visit) }
        }
        instrumentation.uiAutomation.windows.forEach { it.root?.let(::visit) }
        return found
    }

    private fun tap(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
            val event =
                MotionEvent.obtain(
                    now,
                    now + if (action == MotionEvent.ACTION_UP) 80 else 0,
                    action,
                    x,
                    y,
                    0,
                )
            instrumentation.uiAutomation.injectInputEvent(event, true)
            event.recycle()
        }
    }

    private fun await(predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15000
        while (SystemClock.uptimeMillis() < deadline) {
            if (predicate()) return
            SystemClock.sleep(100)
        }
        assertTrue(
            "Expected Android UI state was not reached. Nodes: ${nodes().map { "${it.text}:${it.contentDescription}" }}",
            predicate(),
        )
    }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use {
                it.readBytes().toString(Charsets.UTF_8)
            }
        }

    private companion object {
        /** Close enough to Chrome to be offered, too far to be opened without asking. */
        const val WEAK_APP_NAME = "Chrxyzw"
    }
}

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
import android.os.Process
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.WindowManager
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
        shell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        assertTrue("Overlay permission required", Settings.canDrawOverlays(context))
        shell("pm grant ${context.packageName} android.permission.RECORD_AUDIO")
        prefs.chatGptEnabled = true
        prefs.assistantEnabled = true
        prefs.assistantOnLeft = false
        prefs.assistantHeightPercent = 30
        instrumentation.uiAutomation.serviceInfo =
            instrumentation.uiAutomation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
        shell("am start -W -a android.intent.action.SHOW_ALARMS")
        await { nodes().any { it.packageName?.toString() == "com.google.android.deskclock" } }
        activity = instrumentation.startActivitySync(AssistantActivity.intent(context))
        instrumentation.runOnMainSync {
            assertTrue("Marker service must start", AssistantOverlayService.sync(activity!!))
        }
    }

    @After
    fun cleanUp() {
        if (originalHome.isBlank()) return
        instrumentation.runOnMainSync {
            if (prefs.deepModeActive) DeepModeManager.disable(context)
            prefs.assistantEnabled = false
            AssistantOverlayService.sync(context)
            activity?.finish()
        }
        if (originalHome.isNotBlank()) shell("cmd package set-home-activity $originalHome")
    }

    @Test
    fun markerSurvivesAnotherAppAndOpensCompactAssistant() {
        context.startActivity(
            Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        await { nodes().any { it.packageName?.toString() == "com.google.android.deskclock" } }
        await { marker() != null }
        val bounds = Rect().also { marker()!!.getBoundsInScreen(it) }
        tap(bounds.centerX().toFloat(), bounds.centerY().toFloat())
        await { assistantControl() != null }
        assertNull("Hide the separate marker while the capsule is open", marker())
        val control = Rect().also { assistantControl()!!.getBoundsInScreen(it) }
        assertTrue(
            "Capsule should stay near the tapped marker",
            kotlin.math.abs(control.centerY() - bounds.centerY()) < bounds.height(),
        )
        shell("input keyevent KEYCODE_BACK")
        await { nodes().any { it.packageName?.toString() == "com.google.android.deskclock" } }
        assertNotNull(marker())
    }

    @Test
    fun disablingIntegrationRemovesMarker() {
        instrumentation.runOnMainSync { activity!!.finish() }
        await { marker() != null }
        instrumentation.runOnMainSync { prefs.chatGptEnabled = false }
        await { marker() == null }
    }

    @Test
    fun disablingMarkerImmediatelyAfterRequestingStartDoesNotCrash() {
        instrumentation.runOnMainSync {
            repeat(5) {
                prefs.assistantEnabled = true
                AssistantOverlayService.sync(activity!!)
                prefs.assistantEnabled = false
                AssistantOverlayService.sync(activity!!)
            }
        }
        await { marker() == null }
        instrumentation.waitForIdleSync()
        assertFalse(AssistantOverlayService.enabled(context))
    }

    @Test
    fun changingDefaultLauncherRemovesMarkerAndBlocksRestart() {
        instrumentation.runOnMainSync { activity!!.finish() }
        await { marker() != null }
        activity = instrumentation.startActivitySync(AssistantActivity.intent(context))
        shell(
            "cmd package set-home-activity com.google.android.apps.nexuslauncher/.NexusLauncherActivity"
        )
        await { !context.isDefaultLauncher() }
        await { marker() == null }
        assertTrue("Keep the opt-in preference for returning to FTW", prefs.assistantEnabled)
        instrumentation.runOnMainSync {
            assertFalse(AssistantOverlayService.sync(activity!!))
        }
        await {
            nodes().any {
                it.text?.toString() == "Set FTW as your default launcher to use the assistant."
            }
        }
        assertNull(marker())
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
        await { marker() == null }
    }

    @Test
    fun returningFromAssistantLaunchedAppKeepsHomeDefaultState() = runBlocking {
        val firstOpen = prefs.firstOpen
        val firstOpenTime = prefs.firstOpenTime
        val onboardingDone = prefs.onboardingDone
        val hideSetDefault = prefs.hideSetDefaultLauncher
        var home: MainActivity? = null
        try {
            prefs.firstOpen = false
            prefs.firstOpenTime = System.currentTimeMillis()
            prefs.onboardingDone = true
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
                await { marker() != null }
            }
        } finally {
            instrumentation.runOnMainSync { home?.finish() }
            prefs.firstOpen = firstOpen
            prefs.firstOpenTime = firstOpenTime
            prefs.onboardingDone = onboardingDone
            prefs.hideSetDefaultLauncher = hideSetDefault
        }
    }

    @Test
    fun markerReturnsAfterLeavingProtectedSettings() {
        instrumentation.runOnMainSync { activity!!.finish() }
        await { marker() != null }
        context.startActivity(
            Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        await { nodes().any { it.packageName?.toString() == "com.android.settings" } }
        await { marker() == null }
        context.startActivity(
            Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        await { marker() != null }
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
        instrumentation.runOnMainSync { assertFalse(DeepModeManager.enable(activity!!)) }
        assertFalse(prefs.deepModeActive)
    }

    @Test
    fun deepModeCommandStartsAndEndsFtwFocus() = runBlocking {
        shell("cmd notification allow_dnd ${context.packageName}")
        val executor = ChatGptToolExecutor(context) { context.isDefaultLauncher() }
        val on =
            executor.execute(
                "set_deep_mode",
                JSONObject("{\"active\":true,\"description\":null}"),
                userApproved = true,
            )
        assertTrue(on.getBoolean("ok"))
        assertTrue(prefs.deepModeActive)
        val notifications = context.getSystemService(NotificationManager::class.java)
        await {
            notifications.currentInterruptionFilter ==
                NotificationManager.INTERRUPTION_FILTER_PRIORITY
        }
        val off =
            executor.execute(
                "set_deep_mode",
                JSONObject("{\"active\":false,\"description\":null}"),
                userApproved = true,
            )
        assertTrue(off.getBoolean("ok"))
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
    fun appLaunchUsesInstalledNameAndCannotBypassHiddenAppsOrDismissal() = runBlocking {
        val args = JSONObject().put("query", "Clock").put("profile", JSONObject.NULL)
        val executor = ChatGptToolExecutor(context) { context.isDefaultLauncher() }
        val hiddenBefore = prefs.hiddenApps
        try {
            prefs.hiddenAppsUpdated = true
            prefs.hiddenApps =
                (hiddenBefore + "com.google.android.deskclock|${Process.myUserHandle()}")
                    .toMutableSet()
            val hidden = executor.execute("open_app", args, userApproved = true)
            assertEquals("app_unavailable", hidden.getJSONObject("error").getString("code"))
            prefs.hiddenApps = hiddenBefore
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
        } finally {
            prefs.hiddenApps = hiddenBefore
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
    fun fuzzyAppChoiceIsNativeHiddenSafeAndConsumedOnce() = runBlocking {
        val tools = AssistantTools(context) { true }
        val output =
            tools.execute(
                "open_app",
                JSONObject().put("query", "zzzzzzzzzzzzzzzzzzzz").put("profile", JSONObject.NULL),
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
        lateinit var model: AssistantViewModel
        instrumentation.runOnMainSync {
            model =
                ViewModelProvider(activity!! as AssistantActivity)[AssistantViewModel::class.java]
        }
        await { model.visible }
        instrumentation.runOnMainSync { model.submit("open zzzzzzzzzzzzzzzzzzzz") }
        await { model.state.value.reply?.choices?.isNotEmpty() == true }
        // Recognition can still be waiting for speech; end it so choices become visible.
        instrumentation.runOnMainSync {
            (activity as AssistantActivity).onError(android.speech.SpeechRecognizer.ERROR_NO_MATCH)
        }
        await { nodes().any { it.text?.toString() == "None of these" } }
        SystemClock.sleep(8500)
        assertFalse("Confirmation must remain open until answered", activity!!.isFinishing)
        nodes()
            .first { it.text?.toString() == "None of these" }
            .performAction(AccessibilityNodeInfo.ACTION_CLICK)
        await { model.state.value.reply?.text?.startsWith("Cancelled") == true }
        assertTrue(model.state.value.reply!!.choices.isEmpty())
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
    fun fuzzyContactUsesSavedNumberAndRevalidatesBeforeConfirmation() = runBlocking {
        val contactPermission = "android.permission.READ_CONTACTS"
        shell("pm grant ${context.packageName} $contactPermission")
        instrumentation.uiAutomation.adoptShellPermissionIdentity(
            "android.permission.WRITE_CONTACTS",
            contactPermission,
        )
        val resolver = context.contentResolver
        val raw = android.provider.ContactsContract.RawContacts.CONTENT_URI
        val dataUri = android.provider.ContactsContract.Data.CONTENT_URI
        val inserted = mutableListOf<android.net.Uri>()
        fun addContact(name: String, number: String) {
            val uri =
                resolver.insert(
                    raw,
                    android.content.ContentValues().apply {
                        putNull(android.provider.ContactsContract.RawContacts.ACCOUNT_NAME)
                        putNull(android.provider.ContactsContract.RawContacts.ACCOUNT_TYPE)
                    },
                )!!
            inserted += uri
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
                        android.provider.ContactsContract.CommonDataKinds.StructuredName
                            .DISPLAY_NAME,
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
        }
        try {
            addContact("Shubha Banerjee FTWTest", "+15550101234")
            val captured = mutableListOf<Intent>()
            val wrapper =
                object : ContextWrapper(context) {
                    override fun startActivity(intent: Intent) {
                        captured += Intent(intent)
                    }
                }
            val tools = AssistantTools(wrapper) { true }
            val strong =
                tools.execute("call_contact", JSONObject().put("query", "Shubho Bannergi FTWTest"))
            assertTrue(strong.toString(), strong.getBoolean("ok"))
            assertEquals("+15550101234", captured.single().data?.schemeSpecificPart)
            assertTrue(captured.single().action in listOf(Intent.ACTION_CALL, Intent.ACTION_DIAL))
            captured.clear()
            addContact("Shubha Banerjee FTWTest", "+15550105678")
            val ambiguous =
                tools.execute("call_contact", JSONObject().put("query", "Shubha Banerjee FTWTest"))
            val choices = ambiguous.getJSONObject("data").getJSONArray("choices")
            assertEquals(2, choices.length())
            val id = choices.getJSONObject(0).getString("id")
            inserted.forEach { resolver.delete(it, null, null) }
            inserted.clear()
            assertEquals(
                "contact_changed",
                tools.confirm(id).getJSONObject("error").getString("code"),
            )
            assertTrue(captured.isEmpty())
        } finally {
            inserted.forEach { resolver.delete(it, null, null) }
            com.vkpdeveloper.ftw.helper.ContactsHelper.clearCache()
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }

    private fun openAssistantOverChrome() {
        context.startActivity(
            context.packageManager.getLaunchIntentForPackage("com.android.chrome")!!
        )
        await { nodes().any { it.packageName?.toString() == "com.android.chrome" } }
        await { activity!!.isDestroyed }
        activity = instrumentation.startActivitySync(AssistantActivity.intent(context))
        await { assistantControl() != null }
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
            AppIndex.apps(context, prefs, includeRegularApps = true, includeHiddenApps = false)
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
        await { assistantControl() != null }
        assertFalse(nodes().any { it.packageName?.toString() == "com.google.android.deskclock" })
        instrumentation.runOnMainSync { activity!!.finish() }
        await { nodes().any { it.packageName?.toString() == "com.android.chrome" } }
        assertFalse(nodes().any { it.packageName?.toString() == "com.google.android.deskclock" })
    }

    @Test
    fun idleMarkerRetractsAndCapsuleFollowsBothEdges() {
        instrumentation.runOnMainSync { activity!!.finish() }
        await { marker() != null }
        for (onLeft in listOf(false, true)) {
            if (onLeft) {
                val start = Rect().also { marker()!!.getBoundsInScreen(it) }
                shell(
                    "input swipe ${start.centerX()} ${start.centerY()} ${start.width() / 2} ${start.centerY()} 350"
                )
                await { prefs.assistantOnLeft }
            }
            await { marker()?.contentDescription?.contains("Edge tab") == true }
            val bounds = Rect().also { marker()!!.getBoundsInScreen(it) }
            val density = context.resources.displayMetrics.density
            assertTrue(
                "Collapsed marker retains its tap target",
                bounds.width() >= 47 * density && bounds.height() >= 47 * density,
            )
            val screenWidth = context.resources.displayMetrics.widthPixels
            assertTrue(if (onLeft) bounds.left < 10 else screenWidth - bounds.right < 10)
            capture(if (onLeft) "edge-tab-left.png" else "edge-tab-right.png")
            tap(bounds.centerX().toFloat(), bounds.centerY().toFloat())
            await { assistantControl() != null }
            await { marker() == null }
            val control = Rect().also { assistantControl()!!.getBoundsInScreen(it) }
            assertTrue(
                "Microphone stays on the selected edge",
                if (onLeft) control.centerX() < screenWidth / 2
                else control.centerX() > screenWidth / 2,
            )
            assertTrue(
                "Microphone stays at the saved height",
                kotlin.math.abs(control.centerY() - bounds.centerY()) < bounds.height(),
            )
            shell("input keyevent KEYCODE_BACK")
            await { marker() != null }
        }
    }

    @Test
    fun capsuleKeepsTranscriptAndReceiptInOneSmallWindow() {
        val content = mutableStateOf("Call mummy")
        val choices = mutableStateOf(emptyList<AssistantChoice>())
        val typing = mutableStateOf(false)
        val typed = mutableStateOf("")
        val fontScale = mutableStateOf(1f)
        var selected = ""
        val assistant = activity as AssistantActivity
        instrumentation.runOnMainSync {
            assistant.onError(android.speech.SpeechRecognizer.ERROR_NO_MATCH)
            assistant.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            assistant.setContent {
                FtwTheme {
                    CompositionLocalProvider(
                        LocalDensity provides
                            Density(context.resources.displayMetrics.density, fontScale.value)
                    ) {
                        AssistantCapsule(
                            text = content.value,
                            action = if (typing.value) "Send" else "Speak",
                            onLeft = prefs.assistantOnLeft,
                            listening = false,
                            working = false,
                            typing = typing.value,
                            typed = typed.value,
                            choices = choices.value,
                            needsHelp = false,
                            onAction = {},
                            onClose = { assistant.finish() },
                            onTyping = { typing.value = !typing.value },
                            onTyped = { typed.value = it },
                            onConfirm = { selected = it },
                            onReject = { selected = "none" },
                            onHeight = assistant::updateCapsuleHeight,
                        )
                    }
                }
            }
        }
        try {
            await { nodes().any { it.text?.toString() == "Call mummy" } }
            val transcriptBounds =
                Rect().also {
                    nodes().first { it.text?.toString() == "Call mummy" }.getBoundsInScreen(it)
                }
            assertTrue(
                "Short transcript stays on one line",
                transcriptBounds.height() < 55 * context.resources.displayMetrics.density,
            )
            capture("capsule-transcript.png")
            instrumentation.runOnMainSync { content.value = "Calling Mummy" }
            await { nodes().any { it.text?.toString() == "Calling Mummy" } }
            assertFalse(nodes().any { it.text?.toString() == "Call mummy" })
            capture("capsule-receipt.png")
            val twoLines = "Your cat's name is Mishti.\nShe likes the sunny window."
            instrumentation.runOnMainSync { content.value = twoLines }
            await { nodes().any { it.text?.toString() == twoLines } }
            capture("capsule-two-lines.png")
            val twoLineBounds =
                Rect().also {
                    nodes().first { it.text?.toString() == twoLines }.getBoundsInScreen(it)
                }
            assertTrue(
                "Both text lines have room: $twoLineBounds",
                twoLineBounds.height() >= 30 * context.resources.displayMetrics.density,
            )
            val longReply =
                "$twoLines You can ask about her food, favourite places and daily routine."
            instrumentation.runOnMainSync { content.value = longReply }
            await {
                nodes().any {
                    it.isScrollable &&
                        it.actionList.any { action ->
                            action.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        }
                }
            }
            instrumentation.runOnMainSync { fontScale.value = 1.5f }
            capture("capsule-large-text.png")
            instrumentation.runOnMainSync {
                fontScale.value = 1f
                content.value = "Call Mummy?"
                choices.value = listOf(AssistantChoice("mummy", "Mummy"))
            }
            await { nodes().any { it.text?.toString() == "Mummy" } }
            assertTrue(
                nodes()
                    .first { it.text?.toString() == "Mummy" }
                    .performAction(AccessibilityNodeInfo.ACTION_CLICK)
            )
            await { selected == "mummy" }
            capture("capsule-confirmation.png")
            nodes()
                .first { it.text?.toString() == "Type instead" }
                .performAction(AccessibilityNodeInfo.ACTION_CLICK)
            await { nodes().any { it.isEditable } }
            await {
                instrumentation.uiAutomation.windows.any {
                    it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
                }
            }
            val input = nodes().first { it.isEditable }
            val inputBounds = Rect().also(input::getBoundsInScreen)
            val keyboard =
                Rect().also {
                    instrumentation.uiAutomation.windows
                        .first {
                            it.type ==
                                android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
                        }
                        .getBoundsInScreen(it)
                }
            assertTrue("Keyboard must not cover the input", inputBounds.bottom <= keyboard.top)
        } finally {
            instrumentation.runOnMainSync {
                assistant.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    @Test
    fun automaticDismissalReturnsToHomeAndLeavesNoAssistantTask() = runBlocking {
        val repo = com.vkpdeveloper.ftw.tasks.TasksRepository(context)
        val day = com.vkpdeveloper.ftw.tasks.TaskDay.today()
        val label = "FTW dismissal test ${SystemClock.uptimeMillis()}"
        val before = repo.tasksOn(day).map { it.id }.toSet()
        val onboarding = prefs.onboardingDone
        val firstOpen = prefs.firstOpen
        val firstOpenTime = prefs.firstOpenTime
        try {
            prefs.firstOpen = false
            prefs.firstOpenTime = System.currentTimeMillis()
            prefs.onboardingDone = true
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
            activity = instrumentation.startActivitySync(AssistantActivity.intent(context))
            val taskId = activity!!.taskId
            lateinit var model: AssistantViewModel
            instrumentation.runOnMainSync {
                val assistant = activity as AssistantActivity
                assistant.onError(android.speech.SpeechRecognizer.ERROR_NO_MATCH)
                model = ViewModelProvider(assistant)[AssistantViewModel::class.java]
                model.submit("add task $label")
            }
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
            prefs.onboardingDone = onboarding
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
                "Hello, Nori.",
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

    private fun assistantControl() =
        nodes().firstOrNull {
            it.packageName?.toString() == context.packageName &&
                it.contentDescription?.toString() in
                    listOf("Speak", "Done", "Cancel", "Send", "Close")
        }

    private fun marker() =
        nodes().firstOrNull {
            it.contentDescription?.toString()?.startsWith("FTW assistant.") == true
        }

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
}

package com.vkpdeveloper.ftw.link

import android.content.Context
import android.content.SharedPreferences
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.homeline.LiveLines
import com.vkpdeveloper.ftw.profiles.ProfileStore
import com.vkpdeveloper.ftw.tasks.TasksRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Phone state computers follow. Watching starts with the first connected
 * computer and stops with the last, so nothing runs while none is there.
 */
object LinkWatchers {
    private var jobs: List<Job> = emptyList()
    private var prefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var habitsListener: (() -> Unit)? = null
    @Volatile private var lastAppearance: String? = null

    /** Everything a computer shows on connect, then live changes for the session. */
    @Synchronized
    fun onSessionStarted(context: Context, connection: LinkConnection) {
        val app = context.applicationContext
        // Starting the device and media watchers publishes their state to
        // everyone already, so this connection only needs them sent when the
        // watchers were running before it came.
        val first = jobs.isEmpty()
        if (first) start(app)
        if (!first) connection.send(LinkDevice.status(app))
        connection.send(LinkCalm.deepState(app))
        connection.send(LinkCalm.profileState(app))
        if (LinkFeatures.calls(app)) connection.send(LinkCalls.stateJson())
        connection.send(LinkLive.state(app))
        if (!first && "media" in LinkFeatures.current(app)) connection.send(LinkMedia.state(app))
    }

    @Synchronized
    fun onSessionEnded(context: Context, noneLeft: Boolean) {
        if (!noneLeft) return
        val app = context.applicationContext
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        prefsListener?.let { app.getSharedPreferences(PREFS, 0).unregisterOnSharedPreferenceChangeListener(it) }
        prefsListener = null
        habitsListener?.let { HabitsRegistry.listeners.remove(it) }
        habitsListener = null
        LinkDevice.stop(app)
        LinkKeepAlive.stopWatchingScreen(app)
        PhoneLan.stopWatching(app)
        LinkMedia.stop()
        LinkLive.reset()
        LinkCalls.stop(app)
        LinkSms.stop(app)
        LinkCallLog.stop(app)
        ScreenMirror.stopUnlessHeld(app)
        LinkCamera.stop(app)
        LinkScreenshots.stop(app)
        LinkContacts.stop(app)
        LinkAppsChanged.stop(app)
    }

    /** A Computers switch changed: features and the watchers that depend on them follow. */
    fun onSwitchesChanged(context: Context) {
        val app = context.applicationContext
        if (!Link.hasReady) return
        if (LinkFeatures.calls(app)) LinkCalls.start(app) else LinkCalls.stop(app)
        LinkSms.sync(app)
        LinkCallLog.sync(app)
        if (!LinkFeatures.camera(app)) LinkCamera.turnedOff(app)
        Link.featuresChanged()
        LinkLive.publish(app)
        LinkNotifications.retractTurnedOff(app)
        LinkDevice.refresh(app)
        LinkContacts.start(app)
    }

    private fun start(app: Context) {
        LinkDevice.start(app)
        LinkKeepAlive.watchScreen(app)
        PhoneLan.watch(app)
        LinkMedia.start(app)
        LinkCalls.start(app)
        LinkSms.sync(app)
        LinkCallLog.sync(app)
        LinkScreenshots.start(app)
        LinkContacts.start(app)
        LinkAppsChanged.start(app)
        val scope = Link.scope
        jobs = listOf(
            scope.launch {
                DeepModeManager.changes.drop(1).collect {
                    Link.broadcast(LinkCalm.deepState(app))
                    MirrorStatusBar.notificationsChanged()
                }
            },
            // What a computer may see was changed on its page.
            scope.launch { LinkPermissions.choices.drop(1).collect { MirrorStatusBar.notificationsChanged() } },
            // Deep mode holds blocked apps' live updates back, so it counts as a change too.
            scope.launch { LiveLines.lines.combine(DeepModeManager.changes) { _, _ -> }.collect { LinkLive.publish(app) } },
            scope.launch {
                ProfileStore.state.map { it.activeId to it.profiles.map { p -> p.id to p.name } }
                    .distinctUntilChanged().drop(1)
                    .collect { Link.broadcast(LinkCalm.profileState(app)) }
            },
            scope.launch { TasksRepository.changes.drop(1).collect { changed("tasks") } },
            scope.launch { HabitsRepository(app).observeChangeTicks().drop(1).collect { changed("habits") } },
            scope.launch {
                val day = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                val end = Calendar.getInstance()
                val start = (end.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -30) }
                SpentsDatabase.getInstance(app).spentsDao()
                    .observeRangeSpend(day.format(start.time), day.format(end.time))
                    .distinctUntilChanged().drop(1)
                    .collect { changed("spends") }
            },
        )
        val habits = { changed("habits") }
        HabitsRegistry.listeners += habits
        habitsListener = habits
        lastAppearance = Link.appearance(app).toString()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in APPEARANCE_KEYS) publishAppearance(app)
            if (key in NOTIFICATION_KEYS) MirrorStatusBar.notificationsChanged()
        }
        app.getSharedPreferences(PREFS, 0).registerOnSharedPreferenceChangeListener(listener)
        prefsListener = listener
    }

    private fun changed(kind: String) = Link.broadcast(JSONObject().put("t", "sync.changed").put("kind", kind))

    private fun publishAppearance(app: Context) {
        val next = Link.appearance(app)
        val text = next.toString()
        if (text == lastAppearance) return
        lastAppearance = text
        Link.broadcast(next)
    }

    private const val PREFS = "com.vkpdeveloper.ftw"
    private val APPEARANCE_KEYS = setOf("APP_FONT", "APP_INK")
    /** Which notifications computers may see; deep mode itself tells [DeepModeManager.changes]. */
    private val NOTIFICATION_KEYS = setOf(Prefs.COMPANION_NOTIFICATIONS, Prefs.COMPANION_NOTIFICATIONS_OFF, Prefs.DEEP_MODE_BLOCKED_APPS)
}

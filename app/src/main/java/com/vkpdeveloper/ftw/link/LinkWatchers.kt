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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs [work] once, [waitMs] after the last [changed], so a row of taps counts
 * as one. [work] hears whether any of them asked for a reload.
 */
internal class SettledSwitches(
    private val scope: CoroutineScope,
    private val waitMs: Long,
    private val work: (reload: Boolean) -> Unit,
) {
    private val waiting = AtomicReference<Job?>()
    private val reloadAsked = AtomicBoolean()

    fun changed(reload: Boolean) {
        if (reload) reloadAsked.set(true)
        val next = scope.launch {
            delay(waitMs)
            work(reloadAsked.getAndSet(false))
        }
        waiting.getAndSet(next)?.cancel()
    }
}

/**
 * Phone state computers follow. Watching starts with the first connected
 * computer and stops with the last, so nothing runs while none is there.
 */
object LinkWatchers {
    private var jobs: List<Job> = emptyList()
    private var prefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var habitsListener: (() -> Unit)? = null
    @Volatile private var lastAppearance: String? = null
    private val settled = SettledSwitches(Link.scope, SWITCHES_SETTLE_MS) { reload -> switchesSettled(Link.context, reload) }
    /** What [notificationRules] said at the last switch, or when watching started. */
    private val lastRules = AtomicReference<Pair<Set<String>, Boolean>?>()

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

    /**
     * A Computers switch changed. What was turned off stops reaching computers
     * at once; the rest follows off this thread, once the taps settle.
     */
    fun onSwitchesChanged(context: Context) {
        val app = context.applicationContext
        if (!Link.hasReady) return
        // Starts here too: before Android 12 call state can only be watched from a thread with a looper.
        if (LinkFeatures.calls(app)) LinkCalls.start(app) else LinkCalls.stop(app)
        LinkCallLog.sync(app)
        if (!LinkFeatures.camera(app)) LinkCamera.turnedOff(app)
        LinkLive.publish(app)
        LinkNotifications.retractTurnedOff(app)
        // Compared on every tap, not once they settle: an app turned off and on again was taken back in between.
        val rules = notificationRules(app)
        settled.changed(reload = lastRules.getAndSet(rules) != rules)
    }

    /**
     * Which notifications computers may list: the apps turned off, and whether
     * what Do Not Disturb hides still goes to them. hello says neither, and
     * computers only list them anew when they get one.
     */
    private fun notificationRules(app: Context): Pair<Set<String>, Boolean> =
        Prefs(app).companionNotificationsOff to (LinkFeatures.notifications(app) && LinkDnd.showsThrough(app))

    private fun switchesSettled(app: Context, reload: Boolean) {
        Link.featuresChanged(always = reload)
        // Under onSessionEnded's lock: once the last computer left, nothing starts watching again.
        synchronized(this) {
            if (!Link.hasReady) return
            // Can wait: the text watchers check their switch again before they send anything.
            LinkSms.sync(app)
            LinkDevice.refresh(app)
            LinkContacts.start(app)
        }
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
        lastRules.set(notificationRules(app))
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

    private const val SWITCHES_SETTLE_MS = 500L
    private const val PREFS = "com.vkpdeveloper.ftw"
    private val APPEARANCE_KEYS = setOf("APP_FONT", "APP_INK")
    /** Which notifications computers may see; deep mode itself tells [DeepModeManager.changes]. */
    private val NOTIFICATION_KEYS = setOf(Prefs.COMPANION_NOTIFICATIONS, Prefs.COMPANION_NOTIFICATIONS_OFF, Prefs.DEEP_MODE_BLOCKED_APPS)
}

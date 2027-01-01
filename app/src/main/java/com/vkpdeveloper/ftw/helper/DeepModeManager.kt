package com.vkpdeveloper.ftw.helper

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.storage.FtwRoot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/** One recorded focus block from `deep-work.json`. */
data class DeepWorkSession(
    val startedAt: String,
    val endedAt: String?,
    val totalMinutes: Int,
    val goal: String?,
    val description: String?,
)

/** A session that ran its full length, waiting on home for Finish or 10 more minutes. */
data class DeepModeTimeUp(val startedAt: Long, val endedAt: Long, val goal: String)

/**
 * Deep mode: Do Not Disturb on and social apps blocked until a set end time.
 *
 * The session lives in [Prefs]. It ends on its own at its end time: an
 * inexact alarm (FTW holds no exact-alarm permission) wakes the app, and every
 * check of [isActive] also ends a session whose time has passed, so blocking
 * stops on time even when the alarm is late, after a reboot or process death.
 */
object DeepModeManager {

    private const val CHANNEL_ID = "deep_mode_channel"
    private const val NOTIFICATION_ID = 0xDE_E9

    /** How long after running out home still offers "10 more minutes". */
    private const val TIME_UP_OFFER_MS = 60 * DeepModeTime.MINUTE_MS

    /** Kept from the last check, so [isBlockedApp] can read the picked list without a context. */
    @Volatile
    private var appContext: Context? = null

    private fun keep(context: Context) {
        appContext = context.applicationContext
    }

    private val _changes = MutableStateFlow(0)

    /** Ticks on every start and end, so home redraws even when nothing else changed. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    /** True while a session runs. Ends one whose time has passed, so a late alarm never keeps it going. */
    fun isActive(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        keep(context)
        return Prefs(context).deepModeActive && !endIfDue(context, now)
    }

    /** Whether deep mode blocks [packageName]: the apps picked in Settings > Focus, or the usual social apps. */
    fun isBlockedApp(packageName: String): Boolean {
        val context = appContext ?: return packageName in DeepModeApps.DEFAULT
        return packageName in blockedApps(context)
    }

    fun blockedApps(context: Context): Set<String> {
        keep(context)
        return DeepModeApps.chosen(Prefs(context).deepModeBlockedApps)
    }

    fun setBlockedApps(context: Context, packages: Set<String>) {
        keep(context)
        Prefs(context).deepModeBlockedApps = packages
    }

    /** How many of the blocked apps are on this phone. Asks the system once per app, so call it off the main thread. */
    fun installedBlockedCount(context: Context): Int =
        blockedApps(context).count { runCatching { context.isPackageInstalled(it) }.getOrDefault(false) }

    /** The length the start sheet picks first. */
    fun defaultMinutes(context: Context): Int = DeepModeTime.defaultLength(Prefs(context).deepModeDefaultMinutes)

    /** When the running session ends, or null when none runs. */
    fun endsAt(context: Context, now: Long = System.currentTimeMillis()): Long? {
        if (!isActive(context, now)) return null
        return sessionEndsAt(Prefs(context), now)
    }

    fun clock(context: Context, millis: Long): String =
        DeepModeTime.clock(millis, DateFormat.is24HourFormat(context))

    /** "YouTube opens at 3:40 pm". */
    fun blockedMessage(context: Context, label: String?): String {
        val name = label ?: "This app"
        val endsAt = endsAt(context) ?: return "$name is blocked during deep mode"
        return "$name opens at ${clock(context, endsAt)}"
    }

    /**
     * `deep-work.json` is read, changed and written back, so writes run one
     * at a time, and off the main thread because the root can be a SAF tree.
     */
    private val sessionWriter = Executors.newSingleThreadExecutor()

    /**
     * Starts a session of [minutes] for [goal]. False when FTW has no Do Not
     * Disturb access; the settings screen to grant it is opened instead.
     */
    fun enable(
        context: Context,
        goal: String,
        minutes: Int,
        now: Long = System.currentTimeMillis(),
    ): Boolean = start(context, startedAt = now, endsAt = DeepModeTime.endsAt(now, minutes), goal = goal.trim())

    /** "10 more minutes" after time ran out: the same session, recorded once, carries on. */
    fun extend(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val timeUp = timeUp(context, now) ?: return false
        return start(
            context,
            startedAt = timeUp.startedAt,
            endsAt = DeepModeTime.endsAt(now, DeepModeTime.EXTRA_MINUTES),
            goal = timeUp.goal,
        )
    }

    private fun start(context: Context, startedAt: Long, endsAt: Long, goal: String): Boolean {
        val nm = notificationManager(context)
        if (!nm.isNotificationPolicyAccessGranted) {
            openDndAccess(context)
            return false
        }
        val keepsDnd = keepsUserDnd(Build.VERSION.SDK_INT, nm.currentInterruptionFilter)
        if (!keepsDnd) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        val prefs = Prefs(context)
        prefs.deepModeKeepsDnd = keepsDnd
        prefs.deepModeStartedAt = startedAt
        prefs.deepModeEndsAt = endsAt
        prefs.deepModeGoal = goal
        prefs.deepModeTimeUpAt = 0L
        prefs.deepModeActive = true
        scheduleEnd(context, endsAt)
        showNotification(context)
        _changes.value++
        return true
    }

    /**
     * Ends the running session early and records it with [note]. Returns the
     * minutes it ran, or null when none was running. Always ends it: if Do Not
     * Disturb access was taken away meanwhile, DND is left for the user to
     * turn off rather than sending them to settings just to stop.
     */
    fun endNow(context: Context, note: String = "", now: Long = System.currentTimeMillis()): Int? {
        val prefs = Prefs(context)
        if (!prefs.deepModeActive) return null
        val startedAt = prefs.deepModeStartedAt
        stop(context, prefs, startedAt, endedAt = now, note = note)
        clearSession(prefs)
        _changes.value++
        return DeepModeTime.minutesBetween(startedAt, now)
    }

    /**
     * Ends a session whose time is up, as of its end time rather than now, so
     * one found late after a reboot still records its real length. True when
     * it ended one. Home and a shared screen's status bar both look right at
     * the end time, on their own threads, and only one may end it.
     */
    @Synchronized
    fun endIfDue(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val prefs = Prefs(context)
        if (!prefs.deepModeActive) return false
        val endsAt = sessionEndsAt(prefs, now)
        if (!DeepModeTime.isDue(endsAt, now)) return false
        stop(context, prefs, prefs.deepModeStartedAt, endedAt = endsAt, note = null)
        prefs.deepModeTimeUpAt = endsAt
        showTimeUpNotification(context, prefs.deepModeGoal)
        _changes.value++
        return true
    }

    /** The session that just ran out, while home should still offer the choice. */
    fun timeUp(context: Context, now: Long = System.currentTimeMillis()): DeepModeTimeUp? {
        val prefs = Prefs(context)
        val at = prefs.deepModeTimeUpAt
        if (at <= 0L || prefs.deepModeActive || now - at >= TIME_UP_OFFER_MS) return null
        return DeepModeTimeUp(prefs.deepModeStartedAt, at, prefs.deepModeGoal)
    }

    /** Finish after time ran out. The session is already saved; a [note] is added to it. */
    fun finishTimeUp(context: Context, note: String = ""): Int? {
        val prefs = Prefs(context)
        val at = prefs.deepModeTimeUpAt
        if (at <= 0L || prefs.deepModeActive) return null
        val startedAt = prefs.deepModeStartedAt
        if (note.isNotBlank()) record(context, startedAt, at, prefs.deepModeGoal, note.trim())
        clearSession(prefs)
        notificationManager(context).cancel(NOTIFICATION_ID)
        _changes.value++
        return DeepModeTime.minutesBetween(startedAt, at)
    }

    /**
     * Run when the app process starts, including after a reboot: ends a
     * session that ran out while nothing was running, or puts its alarm and
     * notification back. A stale time-up offer is dropped.
     */
    fun restore(context: Context, now: Long = System.currentTimeMillis()) {
        keep(context)
        val prefs = Prefs(context)
        if (prefs.deepModeActive) {
            if (endIfDue(context, now)) return
            scheduleEnd(context, sessionEndsAt(prefs, now))
            showNotification(context)
        } else if (prefs.deepModeTimeUpAt > 0L && timeUp(context, now) == null) {
            clearSession(prefs)
            notificationManager(context).cancel(NOTIFICATION_ID)
        }
    }

    /**
     * Whether the user's own Do Not Disturb is already on, so the session
     * should neither change it nor turn it off at the end. Only below Android
     * 15: from 15 on an app's DND is its own rule, so turning ours off never
     * touches the user's.
     */
    @VisibleForTesting
    internal fun keepsUserDnd(sdk: Int, currentFilter: Int): Boolean =
        sdk < Build.VERSION_CODES.VANILLA_ICE_CREAM &&
            currentFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            currentFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN

    private fun sessionEndsAt(prefs: Prefs, now: Long): Long {
        val endsAt = prefs.deepModeEndsAt
        if (endsAt > 0L) return endsAt
        // Running since before sessions had a length.
        return DeepModeTime.legacyEndsAt(prefs.deepModeStartedAt, now).also { prefs.deepModeEndsAt = it }
    }

    /** Turns the session off and records it. [note] null keeps any note already saved. */
    private fun stop(context: Context, prefs: Prefs, startedAt: Long, endedAt: Long, note: String?) {
        val nm = notificationManager(context)
        if (!prefs.deepModeKeepsDnd && nm.isNotificationPolicyAccessGranted) {
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        }
        prefs.deepModeActive = false
        prefs.deepModeKeepsDnd = false
        cancelEnd(context)
        nm.cancel(NOTIFICATION_ID)
        if (startedAt > 0L) {
            com.vkpdeveloper.ftw.analytics.Analytics.deepModeEnded(DeepModeTime.minutesBetween(startedAt, endedAt))
            record(context, startedAt, endedAt, prefs.deepModeGoal, note)
        }
    }

    private fun clearSession(prefs: Prefs) {
        prefs.deepModeStartedAt = 0L
        prefs.deepModeEndsAt = 0L
        prefs.deepModeGoal = ""
        prefs.deepModeTimeUpAt = 0L
    }

    private fun record(context: Context, startedAt: Long, endedAt: Long, goal: String, note: String?) {
        val app = context.applicationContext
        sessionWriter.execute {
            runCatching { recordSession(app, startedAt, endedAt, goal, note) }
                .onFailure { it.printStackTrace() }
        }
    }

    private fun recordSession(context: Context, startedAt: Long, endedAt: Long, goal: String, note: String?) {
        val root = FtwRoot.dir(context) ?: return
        val file = FtwRoot.createFile(context, root, "application/json", "deep-work.json") ?: return

        val existingText = context.contentResolver.openInputStream(file.uri)
            ?.bufferedReader()?.use { it.readText() }?.takeIf { it.isNotBlank() }
        val sessions = existingText?.let { runCatching { JSONArray(it) }.getOrNull() } ?: JSONArray()
        val updated = upsertSession(sessions, isoTime(startedAt), isoTime(endedAt), DeepModeTime.minutesBetween(startedAt, endedAt), goal, note)

        context.contentResolver.openOutputStream(file.uri, "wt")?.use {
            it.write(updated.toString(2).toByteArray())
        }
    }

    private fun isoTime(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date(millis))

    /**
     * Writes one session into [sessions], replacing the entry with the same
     * start: "10 more minutes" and a note added after time ran out update the
     * session already saved instead of adding a second one.
     */
    @VisibleForTesting
    internal fun upsertSession(
        sessions: JSONArray,
        startedAt: String,
        endedAt: String,
        totalMinutes: Int,
        goal: String,
        note: String?,
    ): JSONArray {
        val index = (0 until sessions.length()).lastOrNull {
            sessions.optJSONObject(it)?.optString("startedAt") == startedAt
        }
        val previous = index?.let { sessions.optJSONObject(it) }
        val entry = JSONObject()
            .put("startedAt", startedAt)
            .put("endedAt", endedAt)
            .put("totalMinutes", totalMinutes)
            .put("goal", goal)
            .put("description", note ?: previous?.optString("description").orEmpty())
        if (index == null) sessions.put(entry) else sessions.put(index, entry)
        return sessions
    }

    /**
     * Sessions previously written to `deep-work.json`, oldest first. Returns an
     * empty list when no Root is set or the file has never been written; a
     * running session is not included because it has no end time yet.
     */
    fun readSessions(context: Context): List<DeepWorkSession> {
        val root = FtwRoot.readableDir(context) ?: return emptyList()
        val file = FtwRoot.child(context, root, "deep-work.json")?.takeIf { it.isFile } ?: return emptyList()
        val text = runCatching {
            context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return emptyList()
        val array = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val entry = array.optJSONObject(index) ?: return@mapNotNull null
            val startedAt = entry.optString("startedAt").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            DeepWorkSession(
                startedAt = startedAt,
                endedAt = entry.optString("endedAt").takeIf { it.isNotBlank() },
                totalMinutes = entry.optInt("totalMinutes", 0),
                goal = entry.optString("goal").takeIf { it.isNotBlank() },
                description = entry.optString("description").takeIf { it.isNotBlank() },
            )
        }
    }

    /**
     * Minutes of deep work recorded this week. Runs on the writer, so a
     * session that just ended is already counted.
     */
    suspend fun minutesThisWeek(context: Context, now: Long = System.currentTimeMillis()): Int {
        val app = context.applicationContext
        return suspendCancellableCoroutine { continuation ->
            sessionWriter.execute {
                val minutes = runCatching { FocusWeek.minutesThisWeek(readSessions(app), now) }.getOrDefault(0)
                continuation.resume(minutes)
            }
        }
    }

    // ── End alarm ─────────────────────────────────────────────────────────

    private fun endIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        NOTIFICATION_ID,
        Intent(context, DeepModeEndReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Inexact but allowed in Doze, and needs no special permission. A late
     * alarm only leaves Do Not Disturb on a little longer: blocking and home
     * check the end time themselves.
     */
    @VisibleForTesting
    internal fun scheduleEnd(context: Context, endsAt: Long) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, endsAt, endIntent(context))
    }

    private fun cancelEnd(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(endIntent(context))
    }

    // ── Notification ──────────────────────────────────────────────────────

    private fun ensureChannel(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Deep mode",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Shown while deep mode is on"
            setBypassDnd(true)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun openHome(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        NOTIFICATION_ID,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun showNotification(context: Context) {
        val nm = notificationManager(context)
        ensureChannel(nm)
        val prefs = Prefs(context)
        val endsAt = sessionEndsAt(prefs, System.currentTimeMillis())
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hi_notifications_off)
            .setContentTitle(prefs.deepModeGoal.ifBlank { "Deep mode" })
            .setContentText("Ends at ${clock(context, endsAt)}")
            .setContentIntent(openHome(context))
            // Counts down to the end, and still reads right when re-posted after a restart.
            .setWhen(endsAt)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            // Gone at the end even if the app is asleep when the time comes.
            .setTimeoutAfter((endsAt - System.currentTimeMillis()).coerceAtLeast(1L))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSound(null)
            .build()
        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun showTimeUpNotification(context: Context, goal: String) {
        val nm = notificationManager(context)
        ensureChannel(nm)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hi_notifications_off)
            .setContentTitle("Time's up")
            .setContentText(goal.ifBlank { "Deep mode is over" })
            .setContentIntent(openHome(context))
            .setAutoCancel(true)
            .setTimeoutAfter(TIME_UP_OFFER_MS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSound(null)
            .build()
        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun notificationManager(context: Context) =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun openDndAccess(context: Context) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {}
    }
}

/** Wakes the app at a session's end time to end it. */
class DeepModeEndReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        DeepModeManager.endIfDue(context)
    }
}

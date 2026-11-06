package com.vkpdeveloper.ftw.helper

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.storage.FtwRoot
import com.vkpdeveloper.ftw.wellbeing.DeepModeEndWorker
import com.vkpdeveloper.ftw.wellbeing.FocusPlanStore
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** One recorded focus block from `deep-work.json`. */
data class DeepWorkSession(
    val startedAt: String,
    val endedAt: String?,
    val totalMinutes: Int,
    val description: String?,
)

object DeepModeManager {

    private const val CHANNEL_ID = "deep_mode_channel"
    private const val NOTIFICATION_ID = 0xDE_E9

    private val SOCIAL_PACKAGES = setOf(
        "com.instagram.android",
        "com.twitter.android",
        "com.twitter.android.lite",
        "com.facebook.katana",
        "com.facebook.lite",
        "com.facebook.orca",
        "com.snapchat.android",
        "com.zhiliaoapp.musically",
        "com.reddit.frontpage",
        "com.linkedin.android",
        "org.telegram.messenger",
        "com.discord",
        "com.pinterest",
        "com.tumblr",
        "com.vkontakte.android",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.google.android.youtube",
        "tv.twitch.android.app",
    )

    fun isActive(context: Context): Boolean = Prefs(context).deepModeActive

    fun isBlockedApp(packageName: String): Boolean = packageName in SOCIAL_PACKAGES

    /** A social app is blocked unless this session allows it. */
    fun isBlockedApp(context: Context, packageName: String): Boolean =
        isBlockedApp(packageName) && packageName !in FocusPlanStore.allowed(context)

    /**
     * Opening from FTW during a session with allowed apps also keeps to that
     * list, so the launcher steers to the work. Calls and texts stay open.
     */
    fun blocksFromLauncher(context: Context, packageName: String): Boolean {
        if (!isActive(context)) return false
        if (isBlockedApp(context, packageName)) return true
        val allowed = FocusPlanStore.allowed(context)
        if (allowed.isEmpty() || packageName in allowed || packageName == context.packageName) return false
        val dialer = context.getSystemService(android.telecom.TelecomManager::class.java)?.defaultDialerPackage
        val sms = android.provider.Telephony.Sms.getDefaultSmsPackage(context)
        return packageName != dialer && packageName != sms
    }

    /** End time of a session started with one, or null. */
    fun endsAt(context: Context): Long? = if (isActive(context)) FocusPlanStore.endsAt(context) else null

    /** Ends a timed session whose time is up. True when it did. */
    fun endIfDue(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val end = endsAt(context) ?: return false
        if (now < end) return false
        disable(context, FocusPlanStore.task(context).orEmpty())
        return true
    }

    fun blockedMessage(label: String?): String = "${label ?: "This app"} is blocked during deep mode"

    /**
     * `deep-work.json` is read, appended to and written back, so writes run
     * one at a time, and off the main thread because the root can be a SAF tree.
     */
    private val sessionWriter = Executors.newSingleThreadExecutor()

    /**
     * Starts a session. False when FTW has no Do Not Disturb access; the
     * settings screen to grant it is opened instead.
     */
    fun enable(
        context: Context,
        endsAt: Long? = null,
        allowed: Set<String> = emptySet(),
        task: String? = null,
    ): Boolean {
        val nm = notificationManager(context)
        if (!nm.isNotificationPolicyAccessGranted) {
            openDndAccess(context)
            return false
        }
        val keepsDnd = keepsUserDnd(Build.VERSION.SDK_INT, nm.currentInterruptionFilter)
        if (!keepsDnd) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        val prefs = Prefs(context)
        prefs.deepModeKeepsDnd = keepsDnd
        prefs.deepModeStartedAt = System.currentTimeMillis()
        FocusPlanStore.set(context, endsAt, allowed, task)
        prefs.deepModeActive = true
        if (endsAt != null) DeepModeEndWorker.schedule(context, endsAt)
        showNotification(context)
        return true
    }

    /**
     * Ends the session and records it. Always ends it: if Do Not Disturb
     * access was taken away meanwhile, DND is left for the user to turn off
     * rather than sending them to settings just to stop.
     */
    fun disable(context: Context, description: String = "") {
        val prefs = Prefs(context)
        val startedAt = prefs.deepModeStartedAt
        val endedAt = System.currentTimeMillis()
        val nm = notificationManager(context)
        if (!prefs.deepModeKeepsDnd && nm.isNotificationPolicyAccessGranted) {
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        }
        prefs.deepModeActive = false
        prefs.deepModeStartedAt = 0L
        prefs.deepModeKeepsDnd = false
        FocusPlanStore.clear(context)
        DeepModeEndWorker.cancel(context)
        nm.cancel(NOTIFICATION_ID)
        if (startedAt > 0L) {
            val app = context.applicationContext
            sessionWriter.execute {
                runCatching { recordSession(app, startedAt, endedAt, description) }
                    .onFailure { it.printStackTrace() }
            }
        }
    }

    /** Puts the notification back after a reboot or force stop dropped it mid-session. */
    fun restoreNotification(context: Context) {
        if (Prefs(context).deepModeActive) showNotification(context)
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

    private fun recordSession(context: Context, startedAt: Long, endedAt: Long, description: String) {
        val root = FtwRoot.dir(context) ?: return

        val fileName = "deep-work.json"
        val file = FtwRoot.createFile(root, "application/json", fileName) ?: return

        val existingText = context.contentResolver.openInputStream(file.uri)
            ?.bufferedReader()?.use { it.readText() }?.takeIf { it.isNotBlank() }
        val sessions = existingText?.let { runCatching { JSONArray(it) }.getOrNull() } ?: JSONArray()

        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        val totalMinutes = ((endedAt - startedAt) / 60_000L).toInt()
        sessions.put(JSONObject().apply {
            put("startedAt", iso.format(Date(startedAt)))
            put("endedAt", iso.format(Date(endedAt)))
            put("totalMinutes", totalMinutes)
            put("description", description)
        })

        context.contentResolver.openOutputStream(file.uri, "wt")?.use {
            it.write(sessions.toString(2).toByteArray())
        }
    }

    /**
     * Sessions previously written to `deep-work.json`, oldest first. Returns an
     * empty list when no Root is set or the file has never been written; a
     * running session is not included because it has no end time yet.
     */
    fun readSessions(context: Context): List<DeepWorkSession> {
        val root = FtwRoot.readableDir(context) ?: return emptyList()
        val file = root.findFile("deep-work.json")?.takeIf { it.isFile } ?: return emptyList()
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
                description = entry.optString("description").takeIf { it.isNotBlank() },
            )
        }
    }

    private fun showNotification(context: Context) {
        val nm = notificationManager(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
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
        val openHome = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hi_notifications_off)
            .setContentTitle("Deep mode on")
            .setContentText("Hold the timer on home to end it.")
            .setContentIntent(openHome)
            // Session start, so a notification re-posted after a restart still reads "25m".
            .setWhen(Prefs(context).deepModeStartedAt)
            .setShowWhen(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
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

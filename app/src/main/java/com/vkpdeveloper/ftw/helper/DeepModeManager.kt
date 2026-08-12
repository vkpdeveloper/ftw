package com.vkpdeveloper.ftw.helper

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    fun enable(context: Context): Boolean {
        val prefs = Prefs(context)
        showNotification(context)
        setDnd(context, true)
        prefs.deepModeStartedAt = System.currentTimeMillis()
        prefs.deepModeActive = true
        return true
    }

    fun disable(context: Context, description: String = "") {
        val prefs = Prefs(context)
        val startedAt = prefs.deepModeStartedAt
        val endedAt = System.currentTimeMillis()
        setDnd(context, false)
        prefs.deepModeActive = false
        prefs.deepModeStartedAt = 0L
        dismissNotification(context)
        if (startedAt > 0L) {
            recordSession(context, startedAt, endedAt, description)
        }
    }

    fun recordSession(context: Context, startedAt: Long, endedAt: Long, description: String) {
        val prefs = Prefs(context)
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return
        val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUri)) ?: return
        if (!root.canWrite()) return

        val fileName = "deep-work.json"
        val file = root.findFile(fileName) ?: root.createFile("application/json", fileName) ?: return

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
        val rootUri = Prefs(context).moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return emptyList()
        val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUri)) ?: return emptyList()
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
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.deleteNotificationChannel(CHANNEL_ID)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Deep Mode",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Persistent notification while deep mode is active"
                setBypassDnd(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Deep mode active")
            .setContentText("Stay focused. Long-press timer to end session.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setSound(null)
            .build()
        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun dismissNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIFICATION_ID)
    }

    private fun setDnd(context: Context, on: Boolean): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !nm.isNotificationPolicyAccessGranted) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {}
            return false
        }
        val filter = if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                     else NotificationManager.INTERRUPTION_FILTER_ALL
        nm.setInterruptionFilter(filter)
        return true
    }
}

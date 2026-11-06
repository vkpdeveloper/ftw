package com.vkpdeveloper.ftw.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.actions.ActionsSettings
import com.vkpdeveloper.ftw.actions.ActionsConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * "Let important things through" (N35). While Do Not Disturb (or deep mode)
 * silences a notification, rules decide whether it matters: the user's own
 * people and words, calls, a delivery or ride at the door, a bank fraud
 * alert. Those are never hidden by [DndHider], and FTW rings once for them
 * on its own channel, which can pass Do Not Disturb because FTW has its
 * access. Rules only: nothing leaves the phone.
 */
object LetThrough {
    data class Seen(val pkg: String, val conversation: String, val title: String, val text: String, val at: Long) {
        val rule get() = "$pkg|$conversation"

        fun toJson(): JSONObject = JSONObject().put("pkg", pkg).put("conversation", conversation)
            .put("title", title).put("text", text).put("at", at)

        companion object {
            fun fromJson(json: JSONObject) = Seen(
                json.optString("pkg"), json.optString("conversation"),
                json.optString("title"), json.optString("text"), json.optLong("at"),
            )
        }
    }

    /** Why it may pass Do Not Disturb, or null. */
    internal fun reason(config: ActionsConfig, pkg: String, conversation: String, sender: String, text: String, category: String?): String? {
        if ("$pkg|$conversation" in config.neverLetThrough) return null
        val said = "$conversation $sender $text".lowercase()
        val listed = config.alwaysLetThrough.flatMap { it.split(',') }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (listed.any { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(said) }) return "your list"
        if (category == Notification.CATEGORY_CALL) return "a call"
        if (AT_THE_DOOR.containsMatchIn(said)) return "a delivery or ride"
        if (BANK_ALERT.containsMatchIn(said)) return "a bank alert"
        return null
    }

    /** True when [sbn] should stay in the shade during Do Not Disturb. */
    fun keeps(context: Context, sbn: StatusBarNotification): Boolean {
        val config = ActionsSettings(context).config
        if (!config.letImportantThrough) return false
        return read(sbn).let { reason(config, sbn.packageName, it.conversation, it.sender, it.text, sbn.notification.category) } != null
    }

    fun onPosted(service: NotificationListenerService, sbn: StatusBarNotification) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (sbn.packageName == service.packageName || !sbn.isClearable) return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val config = ActionsSettings(service).config
        if (!config.letImportantThrough) return
        if (!DndHiding.dndOn(service.currentInterruptionFilter)) return
        val ranking = NotificationListenerService.Ranking()
        // Do Not Disturb already lets this one ring: nothing to do.
        if (service.currentRanking?.getRanking(sbn.key, ranking) != true || ranking.matchesInterruptionFilter()) return
        val line = read(sbn)
        reason(config, sbn.packageName, line.conversation, line.sender, line.text, sbn.notification.category) ?: return
        val store = store(service)
        val token = "${sbn.key}@${sbn.postTime}"
        if (store.getString(KEY_LAST, null) == token) return
        store.edit { putString(KEY_LAST, token) }
        ring(service, sbn, line)
        val seen = Seen(sbn.packageName, line.conversation, line.title, line.text, System.currentTimeMillis())
        val kept = list(service).filterNot { it.rule == seen.rule && seen.at - it.at < SAME_MS } + seen
        store.edit { putString(KEY_SEEN, JSONArray(kept.takeLast(MAX_SEEN).map { it.toJson() }).toString()) }
    }

    /** What was let through since [since], newest first, for the deep mode end card. */
    fun since(context: Context, since: Long): List<Seen> = list(context).filter { it.at >= since }.sortedByDescending { it.at }

    /** "Not important": that app and chat no longer get through. */
    fun notImportant(context: Context, seen: Seen) {
        ActionsSettings(context).update { it.copy(neverLetThrough = (it.neverLetThrough + seen.rule).distinct().takeLast(200)) }
        store(context).edit { putString(KEY_SEEN, JSONArray(list(context).filterNot { it.rule == seen.rule }.map { it.toJson() }).toString()) }
    }

    private fun list(context: Context): List<Seen> = runCatching {
        val array = JSONArray(store(context).getString(KEY_SEEN, "[]"))
        List(array.length()) { Seen.fromJson(array.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private data class Line(val title: String, val conversation: String, val sender: String, val text: String)

    private fun read(sbn: StatusBarNotification): Line {
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val conversation = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()?.ifEmpty { null } ?: title
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty().trim()
        return Line(title, conversation, title, text)
    }

    private fun ring(context: Context, sbn: StatusBarNotification, line: Line) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL) == null) {
            // Honored because FTW has Do Not Disturb access; without it the channel just stays quiet.
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Let through", NotificationManager.IMPORTANCE_HIGH).apply { setBypassDnd(true) },
            )
        }
        val app = runCatching {
            context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setSubText(app)
            .setContentTitle(line.title.ifEmpty { app })
            .setContentText(line.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(line.text))
            .setContentIntent(sbn.notification.contentIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        runCatching { manager.notify(sbn.key, NOTIFICATION_ID, notification) }
    }

    private fun store(context: Context) = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)

    private const val CHANNEL = "let_through"
    private const val NOTIFICATION_ID = 0x1E7
    private const val STORE = "ftw_let_through"
    private const val KEY_SEEN = "seen"
    private const val KEY_LAST = "last"
    private const val MAX_SEEN = 30
    private const val SAME_MS = 10 * 60 * 1000L

    private val AT_THE_DOOR = Regex(
        "\\b(at (the|your) (door|gate)|is waiting (for you|outside|at)|has arrived|arrived at your|reached your (location|pickup)|(driver|rider|captain|delivery partner|delivery agent) is (here|nearby|arriving|outside))",
    )
    private val BANK_ALERT = Regex("\\b(fraud|unauthori[sz]ed|suspicious (transaction|activity|login)|card (is |has been )?blocked)\\b")
}

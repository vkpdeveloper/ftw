package com.vkpdeveloper.ftw.link

import android.app.Notification
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/**
 * `agent.timers` (full build, act "timers"): the notifications one clock app
 * shows now, ongoing ones included, so set_timer can say from the app's own
 * notification whether its countdown is running instead of guessing from the
 * screen. Only the app asked about is read, and only when agents may use it.
 * Without notification access the answer says so and lists nothing.
 */
internal object AgentTimers {
    const val REQUEST = "agent.timers"
    const val ACT = "timers"
    private const val MAX = 8

    fun list(context: Context, pkg: String): JSONObject {
        if (pkg.isBlank()) throw LinkError.failed("Say which app's timers to read")
        AgentScreen.ensureAllowedApp(context, pkg)
        val service = LinkNotifications.listenerService()
        val out = JSONObject().put("now", System.currentTimeMillis())
        if (service == null) return out.put("access", false).put("timers", JSONArray())
        val shown = runCatching { service.activeNotifications.toList() }.getOrDefault(emptyList())
        val items = JSONArray()
        for (sbn in mine(shown, pkg).take(MAX)) items.put(json(sbn))
        return out.put("access", true).put("timers", items)
    }

    /** [pkg]'s notifications, newest first, without group summaries (they repeat their children). */
    internal fun mine(shown: List<StatusBarNotification>, pkg: String): List<StatusBarNotification> =
        shown.filter { it.packageName == pkg && ((it.notification?.flags ?: 0) and Notification.FLAG_GROUP_SUMMARY) == 0 }
            .sortedByDescending { it.postTime }

    private fun json(sbn: StatusBarNotification): JSONObject {
        val n = sbn.notification
        val x = n.extras
        fun text(key: String) = x.getCharSequence(key)?.toString().orEmpty().take(200)
        return JSONObject()
            .put("title", text(Notification.EXTRA_TITLE))
            .put("text", text(Notification.EXTRA_TEXT))
            .put("sub", text(Notification.EXTRA_SUB_TEXT))
            .put("when", n.`when`)
            .put("chrono", x.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
            .put("countdown", x.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
            .put("ongoing", sbn.isOngoing)
            .put("category", n.category.orEmpty())
            .put("channel", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.channelId.orEmpty() else "")
            .put("buttons", JSONArray(n.actions.orEmpty().mapNotNull { it.title?.toString()?.takeIf { t -> t.isNotBlank() } }))
    }
}

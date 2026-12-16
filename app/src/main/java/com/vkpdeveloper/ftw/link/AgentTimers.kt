package com.vkpdeveloper.ftw.link

import android.app.Notification
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONArray
import org.json.JSONObject

/**
 * `agent.timers` (full build, act "timers"): the timer notifications one
 * clock app shows now, ongoing ones included, so set_timer can say from the app's own
 * notification whether its countdown is running instead of guessing from the
 * screen. Only the app asked about is read, only its timer-like notifications,
 * only when agents may use it and never while the phone is locked.
 * Without notification access, or while notifications aren't shared with
 * computers (all of them, or this app's), the answer says so and lists nothing.
 */
internal object AgentTimers {
    const val REQUEST = "agent.timers"
    const val ACT = "timers"
    private const val MAX = 8

    fun list(context: Context, pkg: String): JSONObject {
        if (pkg.isBlank()) throw LinkError.failed("Say which app's timers to read")
        // Like every other agent read: nothing while the phone is locked or its screen is off.
        AgentScreen.ensureAwake(context)
        AgentScreen.ensureAllowedApp(context, pkg)
        val out = JSONObject().put("now", System.currentTimeMillis())
        // What computers may see of notifications decides here too: nothing while sharing is off
        // in Settings > Computers, or for an app turned off there.
        if (!LinkFeatures.notifications(context) || pkg in Prefs(context).companionNotificationsOff) {
            return out.put("access", false).put("off", true).put("timers", JSONArray())
        }
        val service = LinkNotifications.listenerService()
        if (service == null) return out.put("access", false).put("timers", JSONArray())
        val shown = runCatching { service.activeNotifications.toList() }.getOrDefault(emptyList())
        val items = JSONArray()
        for (sbn in mine(shown, pkg).take(MAX)) items.put(json(sbn))
        return out.put("access", true).put("timers", items)
    }

    /**
     * [pkg]'s timer notifications, newest first, without group summaries (they
     * repeat their children). Only ones that look like a timer are listed, so
     * this never hands over an app's messages.
     */
    internal fun mine(shown: List<StatusBarNotification>, pkg: String): List<StatusBarNotification> =
        shown.filter { it.packageName == pkg && ((it.notification?.flags ?: 0) and Notification.FLAG_GROUP_SUMMARY) == 0 && timerish(it.notification) }
            .sortedByDescending { it.postTime }

    /** A countdown or stopwatch (category "stopwatch" is CATEGORY_STOPWATCH, API 31), an alarm-category notification, or one on a timer channel or titled as a timer. */
    private fun timerish(n: Notification?): Boolean {
        if (n == null) return false
        val x = n.extras
        if (x.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN) || x.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) return true
        if (n.category == Notification.CATEGORY_ALARM || n.category == "stopwatch") return true
        val channel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.channelId.orEmpty() else ""
        val title = x.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        return TIMER.containsMatchIn(channel) || TIMER.containsMatchIn(title)
    }

    private val TIMER = Regex("timer", RegexOption.IGNORE_CASE)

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

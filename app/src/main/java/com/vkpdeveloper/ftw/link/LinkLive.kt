package com.vkpdeveloper.ftw.link

import android.content.Context
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.homeline.HomeLineKind
import com.vkpdeveloper.ftw.homeline.HomeLines
import com.vkpdeveloper.ftw.homeline.LiveLine
import com.vkpdeveloper.ftw.homeline.LiveLines
import org.json.JSONArray
import org.json.JSONObject

/**
 * `live.state`: the live notifications home's line shows (a ride, an order,
 * an upload), pushed whole on every change. Part of `notifications`, so the
 * same switch and app choices cover it, and deep mode keeps blocked apps
 * back the same way.
 */
object LinkLive {
    @Volatile private var lastSent: String? = null

    fun state(context: Context): JSONObject {
        val lines = if (LinkFeatures.notifications(context)) LiveLines.lines.value.values.toList() else emptyList()
        val deep = DeepModeManager.isActive(context)
        val off = Prefs(context).companionNotificationsOff
        val shown = lines.filterNot { it.packageName in off || (deep && DeepModeManager.isBlockedApp(it.packageName)) }
        return toJson(shown, System.currentTimeMillis())
    }

    /** In home's order: rides and orders first, then newest. */
    fun toJson(lines: List<LiveLine>, now: Long): JSONObject {
        val items = JSONArray()
        lines.sortedWith(compareBy<LiveLine> { HomeLines.rank(it, now) }.thenByDescending { it.recency }).forEach { line ->
            items.put(
                JSONObject()
                    .put("key", line.key)
                    .put("pkg", line.packageName)
                    .put("appName", line.appLabel)
                    .put("title", line.title)
                    .put("status", line.status)
                    .put("trip", line.kind == HomeLineKind.ORDER)
                    .apply { line.percent?.let { put("percent", it) } },
            )
        }
        return JSONObject().put("t", "live.state").put("items", items)
    }

    /** Sends the state when it changed since the last send. */
    @Synchronized
    fun publish(context: Context) {
        val state = state(context)
        val text = state.toString()
        if (text == lastSent) return
        lastSent = text
        Link.broadcast(state)
    }

    fun reset() {
        lastSent = null
    }
}

package com.vkpdeveloper.ftw.wellbeing

import android.content.Context
import androidx.core.content.edit
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONArray
import org.json.JSONObject

/** One answer to "What for?". A blank [reason] is "Just browsing". */
data class Intention(val pkg: String, val reason: String, val at: Long)

object WhatForRules {
    /** Coming back to the app within this of answering doesn't ask again. */
    const val PASS_MS = 10 * 60_000L

    /** The "Done with ...?" line shows this long after a stated reason, if the app is still in front. */
    const val DONE_CHECK_MS = 2 * 60_000L

    const val LOG_LIMIT = 300

    fun needsAsk(pkg: String, apps: Collection<String>, lastAnsweredAt: Long?, now: Long): Boolean {
        if (pkg !in apps) return false
        val at = lastAnsweredAt ?: return true
        return now < at || now - at >= PASS_MS
    }

    /** Newest distinct reasons for [pkg], for one-tap rows. */
    fun recentReasons(log: List<Intention>, pkg: String, limit: Int = 3): List<String> =
        log.asSequence()
            .filter { it.pkg == pkg && it.reason.isNotBlank() }
            .sortedByDescending { it.at }
            .map { it.reason.trim() }
            .distinctBy { it.lowercase() }
            .take(limit)
            .toList()
}

/**
 * Answers to "What for?", kept on the phone in a prefs file of their own
 * (out of config.json: it is a log, not a setting). The weekly review reads
 * them next to screen time.
 */
class WhatForStore(context: Context) {
    private val appContext = context.applicationContext
    private val file = appContext.getSharedPreferences("what_for", Context.MODE_PRIVATE)

    val apps: List<String> get() = Prefs(appContext).lifeConfig.whatForApps

    fun log(): List<Intention> = runCatching {
        val array = JSONArray(file.getString(KEY_LOG, "[]"))
        List(array.length()) { i ->
            val o = array.getJSONObject(i)
            Intention(o.getString("pkg"), o.optString("reason"), o.getLong("at"))
        }
    }.getOrDefault(emptyList())

    fun record(pkg: String, reason: String, now: Long = System.currentTimeMillis()) {
        val next = (log() + Intention(pkg, reason.trim(), now)).takeLast(WhatForRules.LOG_LIMIT)
        val array = JSONArray()
        next.forEach { array.put(JSONObject().put("pkg", it.pkg).put("reason", it.reason).put("at", it.at)) }
        file.edit { putString(KEY_LOG, array.toString()) }
    }

    fun needsAsk(pkg: String, now: Long = System.currentTimeMillis()): Boolean =
        WhatForRules.needsAsk(pkg, apps, log().lastOrNull { it.pkg == pkg }?.at, now)

    fun recentReasons(pkg: String): List<String> = WhatForRules.recentReasons(log(), pkg)

    fun setAsked(pkg: String, ask: Boolean) {
        val prefs = Prefs(appContext)
        val config = prefs.lifeConfig
        val next = if (ask) (config.whatForApps + pkg).distinct() else config.whatForApps - pkg
        prefs.lifeConfig = config.copy(whatForApps = next)
    }

    private companion object {
        const val KEY_LOG = "log"
    }
}

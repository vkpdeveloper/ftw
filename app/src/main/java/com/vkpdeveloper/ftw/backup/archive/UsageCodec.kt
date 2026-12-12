package com.vkpdeveloper.ftw.backup.archive

import android.content.Context
import com.vkpdeveloper.ftw.ranker.After
import com.vkpdeveloper.ftw.ranker.Usage
import com.vkpdeveloper.ftw.ranker.UsageStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * What search learned from your opens, so a restored phone ranks like the old
 * one: opens per result and what you open after what. The letters you typed
 * stay on the phone.
 */
object UsageCodec {

    const val FILE_NAME = "search/usage.json"
    private const val VERSION = 1

    suspend fun export(context: Context): String {
        val (usage, after) = UsageStore.exportOpens(context)
        return encode(usage, after)
    }

    /** Replaces this phone's counts: they describe the person the backup came from. */
    suspend fun import(context: Context, text: String) {
        val (usage, after) = decode(text)
        UsageStore.restoreOpens(context, usage, after)
    }

    internal fun encode(usage: List<Usage>, after: List<After>): String = JSONObject()
        .put("version", VERSION)
        .put("usage", JSONArray().apply {
            usage.sortedBy { it.itemId }.forEach { u ->
                put(JSONObject()
                    .put("id", u.itemId)
                    .put("opens", u.opens)
                    .put("hours", JSONArray().put(u.h0).put(u.h1).put(u.h2).put(u.h3))
                    .put("at", u.lastAt))
            }
        })
        .put("after", JSONArray().apply {
            after.sortedWith(compareBy({ it.prev }, { it.next })).forEach { a ->
                put(JSONObject().put("prev", a.prev).put("next", a.next).put("count", a.count).put("at", a.lastAt))
            }
        })
        .toString(2)

    internal fun decode(text: String): Pair<List<Usage>, List<After>> {
        val json = JSONObject(text)
        if (json.optInt("version", 0) > VERSION) {
            throw IncompatibleBackupException("This backup's search history was written by a newer version of CalmOS.")
        }
        val usage = ArrayList<Usage>()
        json.optJSONArray("usage")?.let { rows ->
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val id = row.optString("id").takeIf(String::isNotBlank) ?: continue
                val hours = row.optJSONArray("hours")
                fun hour(index: Int) = hours?.optDouble(index, 0.0) ?: 0.0
                usage += Usage(id, row.optDouble("opens", 0.0), hour(0), hour(1), hour(2), hour(3), row.optLong("at"))
            }
        }
        val after = ArrayList<After>()
        json.optJSONArray("after")?.let { rows ->
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val prev = row.optString("prev").takeIf(String::isNotBlank) ?: continue
                val next = row.optString("next").takeIf(String::isNotBlank) ?: continue
                after += After(prev, next, row.optDouble("count", 0.0), row.optLong("at"))
            }
        }
        return usage to after
    }
}

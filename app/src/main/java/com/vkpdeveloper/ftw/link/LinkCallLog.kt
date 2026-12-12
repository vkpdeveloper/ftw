package com.vkpdeveloper.ftw.link

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import com.vkpdeveloper.ftw.link.phone.CallsStore
import org.json.JSONObject

/**
 * `calllog`: the phone's call history, read by ftw itself (full build
 * only, behind Settings > Computers > Call history, off by default). Adds
 * contact names where the call log has none, and tells computers when the
 * history changes while one is connected.
 */
object LinkCallLog {
    private val handler = Handler(Looper.getMainLooper())
    private var observer: ContentObserver? = null
    private val tell = Runnable { Link.broadcast(JSONObject().put("t", "calllog.changed")) }

    /** True while the Call history switch is on and Android granted the call log. */
    fun ready(context: Context): Boolean = CallsStore.ready(context)

    /** Watches the call log while a computer is connected and call history is on; stops otherwise. */
    @Synchronized
    fun sync(context: Context) {
        val app = context.applicationContext
        if (!Link.hasReady || !ready(app)) return stop(app)
        if (observer != null) return
        val next = object : ContentObserver(handler) {
            // A call writes several rows and updates at once; one nudge is enough.
            override fun onChange(selfChange: Boolean) {
                handler.removeCallbacks(tell)
                handler.postDelayed(tell, 1_000)
            }
        }
        val registered = runCatching {
            app.contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, next)
        }.isSuccess
        if (registered) observer = next
    }

    @Synchronized
    fun stop(context: Context) {
        val current = observer ?: return
        observer = null
        handler.removeCallbacks(tell)
        runCatching { context.applicationContext.contentResolver.unregisterContentObserver(current) }
    }

    /**
     * `calllog.list`: newest first, with contact names where the call log's cached name is missing.
     * [after] keeps to calls from that time on, so a computer that has the list asks only for its newest end.
     */
    fun list(context: Context, before: Long, limit: Int, after: Long = 0): JSONObject {
        CallsStore.check(context)
        val result = CallsStore.history(context, before, limit.coerceIn(1, 500), after)
        val calls = result.optJSONArray("calls")
        if (calls != null) {
            for (i in 0 until calls.length()) {
                val call = calls.getJSONObject(i)
                if (call.optString("name").isNotBlank()) continue
                LinkSms.nameFor(context, call.optString("number"))?.let { call.put("name", it) }
            }
        }
        return result
    }
}

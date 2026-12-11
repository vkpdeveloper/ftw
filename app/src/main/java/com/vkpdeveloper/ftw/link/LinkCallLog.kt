package com.vkpdeveloper.ftw.link

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.link.calls.ICallsLink
import com.vkpdeveloper.ftw.link.calls.ICallsListener
import org.json.JSONObject

/**
 * `calllog`: the phone's call history. The call log permission lives in
 * CalmOS Link, like the SMS ones, so the launcher never holds it. Play allows
 * it there for syncing calls to the owner's own computer. The launcher binds
 * Link's calls service while a computer is connected, adds contact names
 * Link has no access to, and tells the computer when the history changes.
 */
object LinkCallLog {
    private const val ACTION = "com.vkpdeveloper.ftw.link.CALLS"

    @Volatile private var remote: ICallsLink? = null
    @Volatile private var ready = false
    private var connection: ServiceConnection? = null

    private val listener = object : ICallsListener.Stub() {
        override fun onChanged() {
            Link.broadcast(JSONObject().put("t", "calllog.changed"))
        }

        override fun onReadyChanged(now: Boolean) {
            if (now == ready) return
            ready = now
            Link.featuresChanged()
        }
    }

    fun ready(): Boolean = remote != null && ready

    @Synchronized
    fun bind(context: Context) {
        if (connection != null) return
        val appContext = context.applicationContext
        if (!LinkSms.installed(appContext)) return
        val next = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val link = ICallsLink.Stub.asInterface(binder)
                remote = link
                runCatching { link.listen(listener) }
                ready = runCatching { link.ready() }.getOrDefault(false)
                Link.featuresChanged()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                remote = null
                ready = false
                Link.featuresChanged()
            }

            override fun onBindingDied(name: ComponentName) {
                unbind(appContext)
                bind(appContext)
            }
        }
        val intent = Intent(ACTION).setPackage(BuildConfig.LINK_PACKAGE)
        // An older Link has no calls service: no binding, and no `calllog` feature.
        val bound = runCatching { appContext.bindService(intent, next, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (bound) connection = next else runCatching { appContext.unbindService(next) }
    }

    @Synchronized
    fun unbind(context: Context) {
        val current = connection ?: return
        connection = null
        runCatching { remote?.unlisten(listener) }
        runCatching { context.applicationContext.unbindService(current) }
        remote = null
        ready = false
    }

    /** `calllog.list`: newest first, with contact names where Link's cached name is missing. */
    fun list(context: Context, before: Long, limit: Int): JSONObject {
        val link = remote ?: throw LinkError.unsupported("Update CalmOS Link on the phone for call history")
        val result = JSONObject(link.history(before, limit))
        result.optJSONObject("error")?.let { throw LinkError(it.optString("code", "failed"), it.optString("msg")) }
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

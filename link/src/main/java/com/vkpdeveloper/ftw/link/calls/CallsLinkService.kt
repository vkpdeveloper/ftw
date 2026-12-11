package com.vkpdeveloper.ftw.link.calls

import android.app.Service
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteCallbackList
import android.provider.CallLog

/**
 * The call history bridge the launcher binds. Android only lets apps signed
 * like this one bind it (the CALLS_BRIDGE signature permission on the
 * manifest entry). While someone listens, a change to the call log tells
 * them to ask again.
 */
class CallsLinkService : Service() {
    private val binder = object : ICallsLink.Stub() {
        override fun ready(): Boolean = CallsStore.ready(this@CallsLinkService)

        override fun history(before: Long, limit: Int): String {
            if (!CallsStore.enabled(this@CallsLinkService)) return CallsStore.error("denied", "Call history is off in CalmOS Link")
            if (!CallsStore.granted(this@CallsLinkService)) return CallsStore.error("denied", "Allow call history for CalmOS Link")
            return runCatching { CallsStore.history(this@CallsLinkService, before, limit.coerceIn(1, 500)).toString() }
                .getOrElse { CallsStore.error("failed", it.message ?: "Could not read call history") }
        }

        override fun listen(listener: ICallsListener) {
            listeners.register(listener)
            watch(applicationContext)
        }

        override fun unlisten(listener: ICallsListener) {
            listeners.unregister(listener)
            if (listeners.registeredCallbackCount == 0) unwatch(applicationContext)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        unwatch(applicationContext)
        super.onDestroy()
    }

    companion object {
        private val listeners = RemoteCallbackList<ICallsListener>()
        private val handler = Handler(Looper.getMainLooper())
        private var observer: ContentObserver? = null
        private val tell = Runnable { each { it.onChanged() } }

        fun readyChanged(context: Context) {
            val ready = CallsStore.ready(context)
            each { it.onReadyChanged(ready) }
            if (!ready) unwatch(context.applicationContext)
            else if (listeners.registeredCallbackCount > 0) watch(context.applicationContext)
        }

        @Synchronized
        private fun watch(context: Context) {
            if (observer != null || !CallsStore.ready(context)) return
            val next = object : ContentObserver(handler) {
                // A call writes several rows and updates at once; one nudge is enough.
                override fun onChange(selfChange: Boolean) {
                    handler.removeCallbacks(tell)
                    handler.postDelayed(tell, 1_000)
                }
            }
            val registered = runCatching {
                context.contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, next)
            }.isSuccess
            if (registered) observer = next
        }

        @Synchronized
        private fun unwatch(context: Context) {
            val current = observer ?: return
            observer = null
            handler.removeCallbacks(tell)
            runCatching { context.contentResolver.unregisterContentObserver(current) }
        }

        @Synchronized
        private fun each(call: (ICallsListener) -> Unit) {
            val count = listeners.beginBroadcast()
            try {
                for (i in 0 until count) runCatching { call(listeners.getBroadcastItem(i)) }
            } finally {
                listeners.finishBroadcast()
            }
        }
    }
}

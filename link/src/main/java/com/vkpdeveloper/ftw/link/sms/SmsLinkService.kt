package com.vkpdeveloper.ftw.link.sms

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.RemoteCallbackList
import org.json.JSONObject

/**
 * The bridge the launcher binds. Android only lets apps signed like this one
 * bind it (the SMS_BRIDGE signature permission on the manifest entry).
 */
class SmsLinkService : Service() {
    private val binder = object : ISmsLink.Stub() {
        override fun ready(): Boolean = SmsStore.ready(this@SmsLinkService)

        override fun threads(limit: Int): String = guarded {
            SmsStore.threads(this@SmsLinkService, limit.coerceIn(1, 200)).toString()
        }

        override fun messages(threadId: Long, before: Long, limit: Int): String = guarded {
            SmsStore.messages(this@SmsLinkService, threadId, before, limit.coerceIn(1, 200)).toString()
        }

        override fun send(address: String, body: String): String = guarded {
            if (address.isBlank() || body.isBlank()) return@guarded SmsStore.error("failed", "Add a number and words")
            SmsStore.send(this@SmsLinkService, address, body)
            "{}"
        }

        override fun listen(listener: ISmsListener) {
            listeners.register(listener)
        }

        override fun unlisten(listener: ISmsListener) {
            listeners.unregister(listener)
        }
    }

    private fun guarded(work: () -> String): String {
        if (!SmsStore.enabled(this)) return SmsStore.error("denied", "Text messages are off in CalmOS Link")
        if (!SmsStore.granted(this)) return SmsStore.error("denied", "Allow text messages for CalmOS Link")
        return runCatching(work).getOrElse { SmsStore.error("failed", it.message ?: "Could not do that") }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    companion object {
        private val listeners = RemoteCallbackList<ISmsListener>()

        fun deliver(message: JSONObject) = each { it.onMessage(message.toString()) }

        fun readyChanged(context: Context) {
            val ready = SmsStore.ready(context)
            each { it.onReadyChanged(ready) }
        }

        @Synchronized
        private fun each(call: (ISmsListener) -> Unit) {
            val count = listeners.beginBroadcast()
            try {
                for (i in 0 until count) runCatching { call(listeners.getBroadcastItem(i)) }
            } finally {
                listeners.finishBroadcast()
            }
        }
    }
}

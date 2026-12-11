package com.vkpdeveloper.ftw.link.sms

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import org.json.JSONObject

/**
 * Picture and group texts for the launcher, behind the same SMS_BRIDGE
 * signature permission and the same Text messages switch as [SmsLinkService].
 */
class MmsLinkService : Service() {
    private val binder = object : IMmsLink.Stub() {
        override fun ready(): Boolean = SmsStore.ready(this@MmsLinkService)

        override fun partInfo(partId: Long): String = guarded {
            MmsStore.partInfo(this@MmsLinkService, partId)?.toString() ?: SmsStore.error("not_found", "That picture is gone")
        }

        override fun part(partId: Long): ParcelFileDescriptor? {
            if (!SmsStore.ready(this@MmsLinkService)) return null
            return runCatching { MmsStore.part(this@MmsLinkService, partId) }.getOrNull()
        }

        override fun maxSize(): Int = MmsSender.maxSize(this@MmsLinkService)

        override fun send(request: String, data: ParcelFileDescriptor?): String {
            val error = SmsStore.blocked(this@MmsLinkService)
            if (error != null) {
                runCatching { data?.close() }
                return error
            }
            return try {
                MmsSender.send(this@MmsLinkService, JSONObject(request), data)
                "{}"
            } catch (e: IllegalArgumentException) {
                SmsStore.error("failed", e.message ?: "Could not send that")
            } catch (e: Exception) {
                Log.w("MmsLinkService", "send failed", e)
                SmsStore.error("failed", "The phone could not send that picture text")
            }
        }
    }

    private fun guarded(work: () -> String): String =
        SmsStore.blocked(this) ?: runCatching(work).getOrElse { SmsStore.error("failed", it.message ?: "Could not do that") }

    override fun onBind(intent: Intent?): IBinder = binder
}

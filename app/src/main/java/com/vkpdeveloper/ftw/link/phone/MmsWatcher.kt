package com.vkpdeveloper.ftw.link.phone

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import com.vkpdeveloper.ftw.link.LinkSms

/**
 * New picture and group texts. Only the default texting app gets the MMS
 * broadcast, so while a computer is connected this watches the MMS store
 * and reports each received MMS once the texting app has downloaded it.
 */
object MmsWatcher {
    private val thread by lazy { HandlerThread("mms-watch").apply { start() } }
    private val handler by lazy { Handler(thread.looper) }
    private var observer: ContentObserver? = null
    @Volatile private var lastId = 0L
    private var app: Context? = null
    private val check = Runnable { report() }

    @Synchronized
    fun start(context: Context) {
        if (observer != null || !SmsStore.ready(context)) return
        val appContext = context.applicationContext
        app = appContext
        val next = object : ContentObserver(handler) {
            // Downloading an MMS writes several rows; look once it settles.
            override fun onChange(selfChange: Boolean) {
                handler.removeCallbacks(check)
                handler.postDelayed(check, 1_500)
            }
        }
        handler.post {
            lastId = runCatching { MmsStore.lastId(appContext) }.getOrDefault(0L)
            // A stop before this ran leaves nothing to register.
            synchronized(this) {
                if (observer === next) runCatching { appContext.contentResolver.registerContentObserver(Uri.parse("content://mms"), true, next) }
            }
        }
        observer = next
    }

    @Synchronized
    fun stop(context: Context) {
        val current = observer ?: return
        observer = null
        handler.removeCallbacks(check)
        runCatching { context.applicationContext.contentResolver.unregisterContentObserver(current) }
    }

    private fun report() {
        val context = app ?: return
        if (observer == null || !SmsStore.ready(context)) return
        val fresh = runCatching { MmsStore.newSince(context, lastId) }.getOrDefault(emptyList())
        fresh.forEach { message ->
            message.optString("id").removePrefix("mms:").toLongOrNull()?.let { if (it > lastId) lastId = it }
            LinkSms.deliver(context, message)
        }
    }
}

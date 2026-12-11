package com.vkpdeveloper.ftw.link

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.link.sms.ISmsLink
import com.vkpdeveloper.ftw.link.sms.ISmsListener
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * `sms`: full text messages live in the separate CalmOS Link app, so the
 * launcher never holds SEND_SMS. The launcher binds Link's service (guarded
 * by a signature permission both apps define) while a computer is
 * connected, and adds contact names, which Link has no access to.
 */
object LinkSms {
    private const val ACTION = "com.vkpdeveloper.ftw.link.SMS"

    @Volatile private var remote: ISmsLink? = null
    @Volatile private var ready = false
    private var connection: ServiceConnection? = null
    private val names = ConcurrentHashMap<String, String>()

    private val listener = object : ISmsListener.Stub() {
        override fun onMessage(message: String) {
            val json = runCatching { JSONObject(message) }.getOrNull() ?: return
            app?.let { withName(it, json) }
            app?.let { LinkMms.withNames(it, json) }
            Link.broadcast(JSONObject().put("t", "sms.new").put("message", json))
        }

        override fun onReadyChanged(now: Boolean) {
            // Link's Text messages switch covers picture texts too.
            LinkMms.refreshReady()
            if (now == ready) return
            ready = now
            Link.featuresChanged()
        }
    }
    @Volatile private var app: Context? = null

    fun installed(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(BuildConfig.LINK_PACKAGE, 0) }.isSuccess &&
            LinkPackage.trusted(context)

    fun ready(context: Context): Boolean = remote != null && ready

    @Synchronized
    fun bind(context: Context) {
        val appContext = context.applicationContext
        // Picture texts and call history are separate services in the same app, each bound once.
        LinkMms.bind(appContext)
        LinkCallLog.bind(appContext)
        if (connection != null) return
        app = appContext
        if (!installed(appContext)) return
        val next = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val link = ISmsLink.Stub.asInterface(binder)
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

            // An update replaces Link's package and ends this binding for good.
            override fun onBindingDied(name: ComponentName) {
                unbind(appContext)
                bind(appContext)
            }
        }
        val intent = Intent(ACTION).setPackage(BuildConfig.LINK_PACKAGE)
        val bound = runCatching { appContext.bindService(intent, next, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (bound) connection = next else runCatching { appContext.unbindService(next) }
    }

    @Synchronized
    fun unbind(context: Context) {
        LinkMms.unbind(context)
        LinkCallLog.unbind(context)
        val current = connection ?: return
        connection = null
        runCatching { remote?.unlisten(listener) }
        runCatching { context.applicationContext.unbindService(current) }
        remote = null
        ready = false
    }

    private fun link(): ISmsLink =
        remote ?: throw LinkError.unsupported("Install CalmOS Link on the phone for text messages")

    private fun parse(text: String): JSONObject {
        val json = JSONObject(text)
        json.optJSONObject("error")?.let { throw LinkError(it.optString("code", "failed"), it.optString("msg")) }
        return json
    }

    fun threads(context: Context, limit: Int): JSONObject {
        val result = parse(link().threads(limit))
        val threads = result.optJSONArray("threads")
        if (threads != null) for (i in 0 until threads.length()) withName(context, threads.getJSONObject(i).also { LinkMms.withNames(context, it) })
        return result
    }

    fun messages(context: Context, threadId: Long, before: Long, limit: Int): JSONObject {
        val result = parse(link().messages(threadId, before, limit))
        val messages = result.optJSONArray("messages")
        if (messages != null) for (i in 0 until messages.length()) LinkMms.withNames(context, messages.getJSONObject(i))
        return result
    }

    fun send(address: String, body: String) {
        parse(link().send(address, body))
    }

    /** Adds `name` from the phone's contacts when ftw can read them. */
    private fun withName(context: Context, json: JSONObject) {
        val address = json.optString("address").takeIf { it.isNotBlank() } ?: return
        nameFor(context, address)?.let { json.put("name", it) }
    }

    /** The contact name for a number, cached while the session lasts. Null without contacts or a match. */
    fun nameFor(context: Context, address: String): String? {
        if (address.isBlank()) return null
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        if (!granted) return null
        val name = names.getOrPut(address) {
            runCatching {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address))
                context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull().orEmpty()
        }
        return name.ifEmpty { null }
    }
}

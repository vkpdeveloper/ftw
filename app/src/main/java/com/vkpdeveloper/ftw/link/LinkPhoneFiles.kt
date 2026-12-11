package com.vkpdeveloper.ftw.link

import android.Manifest
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.provider.Settings
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.files.IFilesLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * `files.*`: the phone's shared storage for a computer's file manager. All
 * files access lives in CalmOS Link, never in ftw, so a Play refusal only
 * stops Link. ftw binds Link's FilesLinkService (signature permission) while
 * a computer is connected and Phone files is on, and passes paths through;
 * Link checks every path stays inside shared storage.
 */
object LinkPhoneFiles {
    private const val ACTION = "com.vkpdeveloper.ftw.link.FILES"
    /** Link's activity on Android 10 and older, where phone files is a prompt only Link can show. */
    private const val LINK_ACTIVITY = "com.vkpdeveloper.ftw.link.sms.LinkActivity"
    /** AppOpsManager.OPSTR_MANAGE_EXTERNAL_STORAGE, which the SDK keeps hidden. */
    private const val OP_ALL_FILES = "android:manage_external_storage"

    @Volatile private var remote: IFilesLink? = null
    private var connection: ServiceConnection? = null
    private val senders = Executors.newCachedThreadPool()

    /**
     * Whether Android lets Link use all files. Read from outside Link so
     * Settings can show it without binding: the app op on Android 11+, the
     * storage permission before.
     */
    fun granted(context: Context): Boolean {
        if (!LinkPackage.trusted(context)) return false
        val pm = context.packageManager
        val info = runCatching { pm.getApplicationInfo(BuildConfig.LINK_PACKAGE, 0) }.getOrNull() ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return pm.checkPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE, BuildConfig.LINK_PACKAGE) == PackageManager.PERMISSION_GRANTED
        }
        val mode = context.getSystemService(AppOpsManager::class.java)
            .unsafeCheckOpNoThrow(OP_ALL_FILES, info.uid, BuildConfig.LINK_PACKAGE)
        return when (mode) {
            AppOpsManager.MODE_ALLOWED -> true
            AppOpsManager.MODE_DEFAULT ->
                pm.checkPermission(Manifest.permission.MANAGE_EXTERNAL_STORAGE, BuildConfig.LINK_PACKAGE) == PackageManager.PERMISSION_GRANTED
            else -> false
        }
    }

    fun enabled(context: Context): Boolean = Prefs(context).companionFiles && granted(context)

    /** Link's All files access page, or Link itself to ask on Android 10 and older. */
    fun grantIntent(): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", BuildConfig.LINK_PACKAGE, null))
        } else {
            Intent().setComponent(ComponentName(BuildConfig.LINK_PACKAGE, LINK_ACTIVITY)).putExtra("ask", "files")
        }

    @Synchronized
    fun bind(context: Context) {
        if (connection != null || !enabled(context)) return
        val app = context.applicationContext
        val next = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                remote = IFilesLink.Stub.asInterface(binder)
            }

            override fun onServiceDisconnected(name: ComponentName) {
                remote = null
            }

            // An update replaces Link's package and ends this binding for good.
            override fun onBindingDied(name: ComponentName) {
                unbind(app)
                bind(app)
            }
        }
        val intent = Intent(ACTION).setPackage(BuildConfig.LINK_PACKAGE)
        val bound = runCatching { app.bindService(intent, next, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (bound) connection = next else runCatching { app.unbindService(next) }
    }

    @Synchronized
    fun unbind(context: Context) {
        val current = connection ?: return
        connection = null
        remote = null
        runCatching { context.applicationContext.unbindService(current) }
    }

    /** Bound Link, waiting a moment for a binding that is still on its way. */
    private suspend fun link(context: Context): IFilesLink {
        if (!enabled(context)) throw LinkError.denied("Phone files is off on the phone")
        remote?.let { return it }
        bind(context)
        return withTimeoutOrNull(3_000) {
            var found = remote
            while (found == null) {
                delay(50)
                found = remote
            }
            found
        } ?: throw LinkError.unsupported("Install CalmOS Link on the phone for phone files")
    }

    /** Runs a Link call, turning its "<code>:<words>" failures into protocol errors. */
    private inline fun <T> call(work: () -> T): T = try {
        work()
    } catch (e: IllegalStateException) {
        val text = e.message.orEmpty()
        val code = text.substringBefore(':', "failed")
        val msg = text.substringAfter(':', text).ifBlank { "Could not do that" }
        throw LinkError(if (code in CODES) code else "failed", msg)
    } catch (e: android.os.RemoteException) {
        throw LinkError.failed("CalmOS Link stopped, try again")
    }

    private val CODES = setOf("denied", "not_found", "busy", "failed")

    suspend fun roots(context: Context): JSONObject {
        val link = link(context)
        return JSONObject(call { link.roots() })
    }

    /** Every entry of a folder; Link hands them out a page at a time to stay under binder limits. */
    suspend fun list(context: Context, path: String): JSONObject {
        val link = link(context)
        val entries = JSONArray()
        var resolved = path
        while (true) {
            val page = JSONObject(call { link.list(path, entries.length()) })
            resolved = page.optString("path", path)
            val items = page.optJSONArray("entries") ?: JSONArray()
            for (i in 0 until items.length()) entries.put(items.get(i))
            if (items.length() == 0 || entries.length() >= page.optInt("total")) break
        }
        return JSONObject().put("path", resolved).put("entries", entries)
    }

    suspend fun stat(context: Context, path: String): JSONObject {
        val link = link(context)
        return JSONObject().put("entry", JSONObject(call { link.stat(path) }))
    }

    suspend fun mkdir(context: Context, folder: String, name: String): JSONObject {
        val link = link(context)
        return JSONObject().put("entry", JSONObject(call { link.mkdir(folder, name) }))
    }

    suspend fun rename(context: Context, path: String, name: String): JSONObject {
        val link = link(context)
        return JSONObject().put("entry", JSONObject(call { link.rename(path, name) }))
    }

    suspend fun delete(context: Context, paths: List<String>): JSONObject {
        val link = link(context)
        return JSONObject().put("deleted", call { link.delete(paths.toTypedArray()) })
    }

    /** Replies with the stream id, then streams the file. */
    suspend fun get(context: Context, connection: LinkConnection, requestId: Int, path: String) {
        val link = link(context)
        val entry = JSONObject(call { link.stat(path) })
        if (entry.optBoolean("dir")) throw LinkError.failed("That is a folder")
        val input = ParcelFileDescriptor.AutoCloseInputStream(call { link.openRead(path) })
        val stream = connection.newStreamId()
        connection.openStream(stream)
        connection.reply(
            requestId,
            JSONObject()
                .put("stream", stream)
                .put("name", entry.optString("name"))
                .put("size", entry.optLong("size"))
                .put("mime", entry.optString("mime").ifBlank { "application/octet-stream" }),
        )
        senders.execute { connection.sendStream(stream, input) }
    }

    /**
     * `files.put`: a sink for the computer's stream into a new file, or null
     * after refusing. Runs on the reader thread, so chunks that follow find
     * the sink; replies once the stream ends and the file is whole.
     */
    fun receive(context: Context, connection: LinkConnection, message: JSONObject): LinkStreamSink? {
        val id = message.optInt("id")
        val stream = message.optInt("stream")
        fun refuse(error: LinkError): LinkStreamSink? {
            connection.replyError(id, error)
            connection.send(JSONObject().put("t", "stream.cancel").put("stream", stream))
            return null
        }
        val link = remote
        if (!enabled(context)) return refuse(LinkError.denied("Phone files is off on the phone"))
        if (link == null) return refuse(LinkError.busy("Phone files is starting, try again"))
        val created = try {
            JSONObject(call { link.create(message.optString("path"), message.optString("name")) })
        } catch (e: LinkError) {
            return refuse(e)
        }
        val target = created.optString("path")
        val output: OutputStream = try {
            ParcelFileDescriptor.AutoCloseOutputStream(call { link.openWrite(target) }).buffered(256 * 1024)
        } catch (e: LinkError) {
            runCatching { link.delete(arrayOf(target)) }
            return refuse(e)
        }
        val digest = MessageDigest.getInstance("SHA-256")
        return object : LinkStreamSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                digest.update(bytes, offset, length)
                output.write(bytes, offset, length)
            }

            override fun end(sha256: String?) {
                val closed = runCatching { output.close() }.isSuccess
                if (!closed || (sha256 != null && !sha256.equals(LinkWire.hex(digest.digest()), ignoreCase = true))) {
                    runCatching { link.delete(arrayOf(target)) }
                    connection.replyError(id, LinkError.failed("The file did not arrive whole"))
                    return
                }
                runCatching { link.written(target) }
                val entry = runCatching { JSONObject(link.stat(target)) }.getOrDefault(created)
                connection.reply(id, JSONObject().put("entry", entry))
            }

            override fun cancel() {
                runCatching { output.close() }
                runCatching { link.delete(arrayOf(target)) }
                if (!connection.closed) connection.replyError(id, LinkError.failed("Stopped"))
            }
        }
    }
}

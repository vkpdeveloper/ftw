package com.vkpdeveloper.ftw.link

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.phone.FilesStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * `files.*`: the phone's shared storage for a computer's file manager. ftw
 * holds All files access itself in the full build, behind Settings >
 * Computers > Phone files; the Play build leaves it out. Every path goes
 * through [FilesStore.resolve], which keeps it inside shared storage.
 */
object LinkPhoneFiles {
    private const val TAG = "LinkPhoneFiles"
    private val senders = Executors.newCachedThreadPool()

    /** Whether Android lets ftw use all files. */
    fun granted(context: Context): Boolean = FilesStore.granted(context)

    fun enabled(context: Context): Boolean = BuildConfig.PHONE_SYNC_FULL && Prefs(context).companionFiles && granted(context)

    /**
     * Android's All files access page for ftw on 11+. Null on 10 and older,
     * where phone files is the storage permissions, asked for at runtime.
     */
    fun grantIntent(context: Context): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", context.packageName, null))
        } else {
            null
        }

    private fun check(context: Context) {
        if (!BuildConfig.PHONE_SYNC_FULL) throw LinkError.unsupported("This version of ftw can't share phone files")
        if (!enabled(context)) throw LinkError.denied("Phone files is off on the phone")
    }

    /** Runs a store call; failures that are not already protocol errors come back as plain words. */
    private inline fun <T> call(work: () -> T): T = try {
        work()
    } catch (e: LinkError) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "files call failed", e)
        throw LinkError.failed(e.message ?: "Could not do that")
    }

    fun roots(context: Context): JSONObject {
        check(context)
        return JSONObject(call { FilesStore.rootsJson(context) })
    }

    /** Every entry of a folder, gathered a page at a time. */
    fun list(context: Context, path: String): JSONObject {
        check(context)
        val entries = JSONArray()
        var resolved = path
        while (true) {
            val page = JSONObject(call { FilesStore.list(context, path, entries.length()) })
            resolved = page.optString("path", path)
            val items = page.optJSONArray("entries") ?: JSONArray()
            for (i in 0 until items.length()) entries.put(items.get(i))
            if (items.length() == 0 || entries.length() >= page.optInt("total")) break
        }
        return JSONObject().put("path", resolved).put("entries", entries)
    }

    fun stat(context: Context, path: String): JSONObject {
        check(context)
        return JSONObject().put("entry", JSONObject(call { FilesStore.stat(context, path) }))
    }

    fun mkdir(context: Context, folder: String, name: String): JSONObject {
        check(context)
        return JSONObject().put("entry", JSONObject(call { FilesStore.mkdir(context, folder, name) }))
    }

    fun rename(context: Context, path: String, name: String): JSONObject {
        check(context)
        return JSONObject().put("entry", JSONObject(call { FilesStore.rename(context, path, name) }))
    }

    fun delete(context: Context, paths: List<String>): JSONObject {
        check(context)
        return JSONObject().put("deleted", call { FilesStore.delete(context, paths.toTypedArray()) })
    }

    /** Replies with the stream id, then streams the file. */
    fun get(context: Context, connection: LinkConnection, requestId: Int, path: String) {
        check(context)
        val entry = JSONObject(call { FilesStore.stat(context, path) })
        if (entry.optBoolean("dir")) throw LinkError.failed("That is a folder")
        val file = call { FilesStore.readable(context, path) }
        val input = call {
            runCatching { FileInputStream(file) }.getOrElse { throw LinkError.failed("Could not open ${file.name}") }
        }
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
        try {
            check(context)
        } catch (e: LinkError) {
            return refuse(e)
        }
        val created = try {
            JSONObject(call { FilesStore.create(context, message.optString("path"), message.optString("name")) })
        } catch (e: LinkError) {
            return refuse(e)
        }
        val target = created.optString("path")
        fun remove() = runCatching { FilesStore.delete(context, arrayOf(target)) }
        val output: OutputStream = try {
            val file = call { FilesStore.writable(context, target) }
            call {
                runCatching { FileOutputStream(file) }.getOrElse { throw LinkError.failed("Could not open ${file.name}") }
            }.buffered(256 * 1024)
        } catch (e: LinkError) {
            remove()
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
                    remove()
                    connection.replyError(id, LinkError.failed("The file did not arrive whole"))
                    return
                }
                runCatching { FilesStore.scan(context, FilesStore.resolve(context, target)) }
                val entry = runCatching { JSONObject(FilesStore.stat(context, target)) }.getOrDefault(created)
                connection.reply(id, JSONObject().put("entry", entry))
            }

            override fun cancel() {
                runCatching { output.close() }
                remove()
                if (!connection.closed) connection.replyError(id, LinkError.failed("Stopped"))
            }
        }
    }
}

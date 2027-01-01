package com.vkpdeveloper.ftw.link

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.util.Size
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.phone.FileSearch
import com.vkpdeveloper.ftw.link.phone.FilesStore
import com.vkpdeveloper.ftw.link.phone.FilesTrash
import com.vkpdeveloper.ftw.link.phone.FilesUsage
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

    /** `files.search`, listed with `phonefiles`. */
    const val SEARCH_FEATURE = "filesSearch"

    /** `files.move`, `files.thumb`, `files.recent`, `files.usage` and the Trash (`files.trash` and so on), listed with `phonefiles`. */
    const val MANAGER_FEATURE = "filesManager"

    /** `files.replace`: a file that arrived takes the place of one with its name, listed with `phonefiles`. */
    const val REPLACE_FEATURE = "filesReplace"

    /** `files.get` with `offset` and `length`, listed with `phonefiles`. */
    const val RANGE_FEATURE = "filesRange"

    /** Thumbnails in the computer's grid, sharp on a high-density screen. */
    private const val THUMB_PX = 320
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
        if (!BuildConfig.PHONE_SYNC_FULL) throw LinkError.unsupported("This version of CalmOS can't share phone files")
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

    fun list(context: Context, path: String): JSONObject {
        check(context)
        return call { FilesStore.list(context, path) }
    }

    /** Files and folders in shared storage whose names hold every word of [query]. */
    fun search(context: Context, query: String, limit: Int): JSONObject {
        check(context)
        return call { FileSearch.search(context, query, limit) }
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

    fun move(context: Context, paths: List<String>, to: String): JSONObject {
        check(context)
        return call { FilesStore.move(context, paths, to) }
    }

    /** The newest files on the phone, by when they came. */
    fun recent(context: Context, limit: Int): JSONObject {
        check(context)
        return call { FileSearch.recent(context, limit) }
    }

    /** What takes the space in a folder. Walks all of it, which can take a while. */
    fun usage(context: Context, path: String): JSONObject {
        check(context)
        return call {
            val trash = trashOf(context)
            val dir = FilesStore.folder(context, path)
            FilesUsage.json(dir, FilesUsage.of(dir, trash::holds))
        }
    }

    /** A small JPEG of a picture or a video's frame. */
    fun thumb(context: Context, path: String): JSONObject {
        check(context)
        val file = call { FilesStore.readable(context, path) }
        val kind = FilesStore.mime(file.name).orEmpty().substringBefore('/')
        val bitmap = runCatching {
            when {
                kind == "video" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    ThumbnailUtils.createVideoThumbnail(file, Size(THUMB_PX, THUMB_PX), null)
                kind == "video" -> @Suppress("DEPRECATION") ThumbnailUtils.createVideoThumbnail(file.path, MediaStore.Video.Thumbnails.MINI_KIND)
                kind == "image" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    ThumbnailUtils.createImageThumbnail(file, Size(THUMB_PX, THUMB_PX), null)
                kind == "image" -> BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 8 })
                else -> null
            }
        }.getOrNull() ?: throw LinkError.notFound("No picture for that file")
        return JSONObject().put("data", LinkMedia.encodeJpeg(bitmap, THUMB_PX))
    }

    // The Trash

    private fun trashOf(context: Context) = FilesTrash(FilesStore.rootFiles(context))

    /** Every path is checked before anything moves. What Android won't let go is counted in `failed`. */
    fun trash(context: Context, paths: List<String>): JSONObject {
        check(context)
        return call {
            val roots = FilesStore.rootFiles(context)
            val files = paths.map { FilesStore.changeable(context, it, roots) }
            val trash = FilesTrash(roots)
            if (files.any(trash::holds)) throw LinkError.failed("That is in the Trash already")
            trash.expire()
            val items = files.mapNotNull { file -> trash.put(file)?.also { FilesStore.scan(context, file) } }
            if (items.isEmpty() && files.isNotEmpty()) throw LinkError.failed(if (files.size == 1) "Could not delete ${files[0].name}" else "Could not delete them")
            JSONObject().put("items", items(items)).put("failed", files.size - items.size)
        }
    }

    /** The one at [path] takes [name] in its folder; what had that name goes to the Trash. */
    fun replace(context: Context, path: String, name: String): JSONObject {
        check(context)
        return JSONObject().put("entry", call { FilesStore.replace(context, trashOf(context), path, name) })
    }

    fun trashed(context: Context): JSONObject {
        check(context)
        return call {
            val trash = trashOf(context)
            trash.expire()
            JSONObject().put("items", items(trash.list()))
        }
    }

    fun restore(context: Context, ids: List<String>): JSONObject {
        check(context)
        return call {
            val trash = trashOf(context)
            var gone: LinkError? = null
            val back = ids.mapNotNull { id ->
                try {
                    trash.restore(id)?.also { FilesStore.scan(context, it) }
                } catch (e: LinkError) {
                    gone = e
                    null
                }
            }
            if (back.isEmpty() && ids.isNotEmpty()) throw gone ?: LinkError.failed("Could not put that back")
            JSONObject().put("entries", JSONArray().apply { back.forEach { put(FilesStore.entry(it)) } }).put("failed", ids.size - back.size)
        }
    }

    /** Deletes [ids] from the Trash for good, or all of it when null. */
    fun emptyTrash(context: Context, ids: List<String>?): JSONObject {
        check(context)
        return JSONObject().put("deleted", call { trashOf(context).empty(ids) })
    }

    private fun items(from: List<FilesTrash.Item>) = JSONArray().apply { from.forEach { put(it.json()) } }

    /**
     * Replies with the stream id, then streams the file. With [offset] and
     * [length] only those bytes go, as [LinkFiles.get] does for a video, so a
     * computer can play a big file while it comes. `modified` lets it notice a
     * file that changed between two parts.
     */
    fun get(context: Context, connection: LinkConnection, requestId: Int, path: String, offset: Long, length: Long?) {
        check(context)
        if (JSONObject(call { FilesStore.stat(context, path) }).optBoolean("dir")) throw LinkError.failed("That is a folder")
        val file = call { FilesStore.readable(context, path) }
        val whole = call {
            runCatching { FileInputStream(file) }.getOrElse { throw LinkError.failed("Could not open ${file.name}") }
        }
        val (entry, range) = try {
            // Read once it is open: a file replaced just before is then described as the one that is sent.
            val now = JSONObject(call { FilesStore.stat(context, path) })
            now to LinkFiles.byteRange(offset, length, now.optLong("size"))
        } catch (e: LinkError) {
            runCatching { whole.close() }
            throw e
        }
        val input = if (range == null) whole else call { LinkFiles.RangeInputStream(whole, range.first, range.last - range.first + 1) }
        val stream = connection.newStreamId()
        connection.openStream(stream)
        val reply = JSONObject()
            .put("stream", stream)
            .put("name", entry.optString("name"))
            .put("size", entry.optLong("size"))
            .put("modified", entry.optLong("modified"))
            .put("mime", entry.optString("mime").ifBlank { "application/octet-stream" })
        if (range != null) reply.put("offset", range.first).put("length", range.last - range.first + 1)
        connection.reply(requestId, reply)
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
        fun remove() {
            FilesStore.arrived(target)
            runCatching { FilesStore.delete(context, arrayOf(target)) }
        }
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
                FilesStore.arrived(target)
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

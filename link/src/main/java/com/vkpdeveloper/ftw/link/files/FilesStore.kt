package com.vkpdeveloper.ftw.link.files

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * How [IFilesLink] fails: an IllegalStateException (one of the few kinds a
 * binder call carries back) whose message is "<code>:<plain words>", with a
 * protocol error code.
 */
object FilesError {
    const val DENIED = "denied"
    const val NOT_FOUND = "not_found"
    const val BUSY = "busy"
    const val FAILED = "failed"

    fun of(code: String, msg: String) = IllegalStateException("$code:$msg")
}

/** Shared storage through plain files, which All files access opens up. */
object FilesStore {
    private const val PAGE = 500

    /** Android 10 and older: the storage permissions Link asks for itself. */
    val legacyPermissions = arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)

    fun granted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            legacyPermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        }

    /** Internal storage first, then SD cards and USB drives that are mounted. */
    fun roots(context: Context): List<Pair<File, String>> {
        val primary = Environment.getExternalStorageDirectory()
        val roots = mutableListOf(primary to "Internal storage")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.getSystemService(StorageManager::class.java).storageVolumes
                .filter { !it.isPrimary && it.state == Environment.MEDIA_MOUNTED }
                .forEach { volume -> volume.directory?.let { roots += it to volume.getDescription(context) } }
        } else {
            // Each removable volume shows up as <root>/Android/data/<package>/files here.
            context.getExternalFilesDirs(null).drop(1).filterNotNull().forEach { dir ->
                val root = dir.path.substringBefore("/Android/data/", "")
                if (root.isNotEmpty()) roots += File(root) to "SD card"
            }
        }
        return roots
    }

    private fun rootFiles(context: Context) = roots(context).map { it.first }

    fun rootsJson(context: Context): String {
        val list = JSONArray()
        roots(context).forEach { (dir, name) ->
            val stat = runCatching { StatFs(dir.path) }.getOrNull()
            list.put(
                JSONObject()
                    .put("path", dir.canonicalPath)
                    .put("name", name)
                    .put("free", stat?.availableBytes ?: 0L)
                    .put("total", stat?.totalBytes ?: 0L),
            )
        }
        return JSONObject().put("roots", list).toString()
    }

    /** [path] inside shared storage, or a refusal. */
    fun resolve(context: Context, path: String): File =
        SafePaths.resolve(rootFiles(context), path)
            ?: throw FilesError.of(FilesError.DENIED, "Only shared storage can be opened")

    private fun existing(context: Context, path: String): File =
        resolve(context, path).takeIf { it.exists() } ?: throw FilesError.of(FilesError.NOT_FOUND, "That is not there any more")

    private fun folder(context: Context, path: String): File =
        existing(context, path).takeIf { it.isDirectory } ?: throw FilesError.of(FilesError.NOT_FOUND, "That is not a folder")

    private fun plainName(raw: String): String =
        SafePaths.name(raw) ?: throw FilesError.of(FilesError.FAILED, "That name cannot be used")

    /** Not a root itself: those are never renamed or deleted. */
    private fun changeable(context: Context, path: String): File {
        val file = existing(context, path)
        if (SafePaths.isRoot(rootFiles(context), file)) throw FilesError.of(FilesError.DENIED, "Storage itself cannot be changed")
        return file
    }

    fun entry(file: File): JSONObject {
        val dir = file.isDirectory
        val json = JSONObject()
            .put("name", file.name)
            .put("path", file.path)
            .put("dir", dir)
            .put("size", if (dir) 0L else file.length())
            .put("modified", file.lastModified())
        if (!dir) mime(file.name)?.let { json.put("mime", it) }
        return json
    }

    private fun mime(name: String): String? {
        val ext = name.substringAfterLast('.', "").lowercase()
        return if (ext.isEmpty()) null else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    }

    fun list(context: Context, path: String, offset: Int): String {
        val dir = folder(context, path)
        val files = dir.listFiles() ?: throw FilesError.of(FilesError.FAILED, "Could not read that folder")
        files.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        val entries = JSONArray()
        files.drop(offset.coerceAtLeast(0)).take(PAGE).forEach { entries.put(entry(it)) }
        return JSONObject().put("path", dir.path).put("total", files.size).put("entries", entries).toString()
    }

    fun stat(context: Context, path: String): String = entry(existing(context, path)).toString()

    fun readable(context: Context, path: String): File =
        existing(context, path).takeIf { it.isFile } ?: throw FilesError.of(FilesError.NOT_FOUND, "That is a folder")

    fun create(context: Context, folder: String, name: String): String {
        val dir = folder(context, folder)
        val free = SafePaths.freeName(plainName(name)) { File(dir, it).exists() }
        val file = File(dir, free)
        if (!file.createNewFile()) throw FilesError.of(FilesError.FAILED, "Could not make $free")
        return entry(file).toString()
    }

    fun writable(context: Context, path: String): File {
        val file = resolve(context, path)
        if (file.isDirectory) throw FilesError.of(FilesError.FAILED, "That is a folder")
        if (file.parentFile?.isDirectory != true) throw FilesError.of(FilesError.NOT_FOUND, "That folder is not there any more")
        return file
    }

    fun mkdir(context: Context, folder: String, name: String): String {
        val target = File(folder(context, folder), plainName(name))
        if (target.exists()) throw FilesError.of(FilesError.BUSY, "${target.name} is already there")
        if (!target.mkdir()) throw FilesError.of(FilesError.FAILED, "Could not make ${target.name}")
        scan(context, target)
        return entry(target).toString()
    }

    fun rename(context: Context, path: String, name: String): String {
        val file = changeable(context, path)
        val target = File(file.parentFile, plainName(name))
        if (target.path == file.path) return entry(file).toString()
        // A change of case only is the same file on case-insensitive storage such as SD cards.
        if (target.exists() && !target.name.equals(file.name, ignoreCase = true)) {
            throw FilesError.of(FilesError.BUSY, "${target.name} is already there")
        }
        if (!file.renameTo(target)) throw FilesError.of(FilesError.FAILED, "Could not rename ${file.name}")
        scan(context, file, target)
        return entry(target).toString()
    }

    fun delete(context: Context, paths: Array<String>): Int {
        val files = paths.map { changeable(context, it) }
        var removed = 0
        files.forEach { file ->
            if (file.deleteRecursively()) removed++
            scan(context, file)
        }
        return removed
    }

    /** Android 11+ indexes plain file changes itself; older versions need a scan to update the gallery. */
    fun scan(context: Context, vararg files: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return
        MediaScannerConnection.scanFile(context, files.map { it.path }.toTypedArray(), null, null)
    }
}

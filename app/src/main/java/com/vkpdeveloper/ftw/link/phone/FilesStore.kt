package com.vkpdeveloper.ftw.link.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.webkit.MimeTypeMap
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.link.LinkError
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared storage through plain files, which All files access opens up.
 * Failures throw [LinkError] with a protocol code and plain words. Only the
 * full build declares All files access; every path goes through [resolve]
 * before it touches storage.
 */
object FilesStore {
    private const val DENIED = "denied"
    private const val NOT_FOUND = "not_found"
    private const val BUSY = "busy"
    private const val FAILED = "failed"

    /** Android 10 and older: the storage permissions, asked for at runtime. */
    val legacyPermissions = arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)

    /** Whether Android lets ftw use all files: All files access on 11+, the storage permissions before. */
    fun granted(context: Context): Boolean {
        if (!BuildConfig.PHONE_SYNC_FULL) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            legacyPermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        }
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

    fun rootFiles(context: Context): List<File> = roots(context).map { it.first }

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

    /**
     * [path] inside shared storage, or a refusal. A request with many paths reads [roots] once and
     * passes them along, but never keeps them for the next one: a card can be taken out in between.
     */
    fun resolve(context: Context, path: String, roots: List<File> = rootFiles(context)): File =
        SafePaths.resolve(roots, path)
            ?: throw LinkError(DENIED, "Only shared storage can be opened")

    fun existing(context: Context, path: String, roots: List<File> = rootFiles(context)): File =
        resolve(context, path, roots).takeIf { it.exists() } ?: throw LinkError(NOT_FOUND, "That is not there any more")

    fun folder(context: Context, path: String, roots: List<File> = rootFiles(context)): File =
        existing(context, path, roots).takeIf { it.isDirectory } ?: throw LinkError(NOT_FOUND, "That is not a folder")

    private fun plainName(raw: String): String =
        SafePaths.name(raw) ?: throw LinkError(FAILED, "That name cannot be used")

    /** Not a root itself: those are never renamed, moved or deleted. */
    fun changeable(context: Context, path: String, roots: List<File> = rootFiles(context)): File {
        val file = existing(context, path, roots)
        if (SafePaths.isRoot(roots, file)) throw LinkError(DENIED, "Storage itself cannot be changed")
        if (arriving.any { FileMoves.holds(file, File(it)) }) throw LinkError(BUSY, "${file.name} is still being added")
        return file
    }

    /** One stat call on 8.0+; older versions, or a path nio refuses, ask [File] for each field. */
    fun entry(file: File): JSONObject {
        val attrs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { Files.readAttributes(file.toPath(), BasicFileAttributes::class.java) }.getOrNull()
        } else {
            null
        }
        val dir = attrs?.isDirectory ?: file.isDirectory
        val json = JSONObject()
            .put("name", file.name)
            .put("path", file.path)
            .put("dir", dir)
            .put("size", if (dir) 0L else attrs?.size() ?: file.length())
            .put("modified", attrs?.lastModifiedTime()?.toMillis() ?: file.lastModified())
        if (!dir) mime(file.name)?.let { json.put("mime", it) }
        return json
    }

    fun mime(name: String): String? {
        val ext = name.substringAfterLast('.', "").lowercase()
        return if (ext.isEmpty()) null else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    }

    /** Every entry of a folder, sorted by name, read and sorted once. */
    fun list(context: Context, path: String): JSONObject {
        val dir = folder(context, path)
        val files = dir.listFiles() ?: throw LinkError(FAILED, "Could not read that folder")
        files.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        val entries = JSONArray()
        files.forEach { entries.put(entry(it)) }
        return JSONObject().put("path", dir.path).put("entries", entries)
    }

    fun stat(context: Context, path: String): String = entry(existing(context, path)).toString()

    fun readable(context: Context, path: String): File =
        existing(context, path).takeIf { it.isFile } ?: throw LinkError(NOT_FOUND, "That is a folder")

    /** Files a computer is still sending, by path. */
    private val arriving = ConcurrentHashMap.newKeySet<String>()

    /** An empty file for a computer to fill. Nothing can rename, move or delete it until [arrived]. */
    fun create(context: Context, folder: String, name: String): String {
        val dir = folder(context, folder)
        val file = FileMoves.claiming {
            val free = SafePaths.freeName(plainName(name)) { File(dir, it).exists() }
            File(dir, free).also {
                if (!it.createNewFile()) throw LinkError(FAILED, "Could not make $free")
                arriving += it.path
            }
        }
        return entry(file).toString()
    }

    /** The file [create] made is whole, or given up on. */
    fun arrived(path: String) {
        arriving -= path
    }

    fun writable(context: Context, path: String): File {
        val file = resolve(context, path)
        if (file.isDirectory) throw LinkError(FAILED, "That is a folder")
        if (file.parentFile?.isDirectory != true) throw LinkError(NOT_FOUND, "That folder is not there any more")
        return file
    }

    fun mkdir(context: Context, folder: String, name: String): String {
        val target = File(folder(context, folder), plainName(name))
        if (target.exists()) throw LinkError(BUSY, "${target.name} is already there")
        if (!FileMoves.claiming { target.mkdir() }) throw LinkError(FAILED, "Could not make ${target.name}")
        scan(context, target)
        return entry(target).toString()
    }

    fun rename(context: Context, path: String, name: String): String {
        val file = changeable(context, path)
        val target = File(file.parentFile, plainName(name))
        if (target.path == file.path) return entry(file).toString()
        // A change of case only is the same file on case-insensitive storage such as SD cards.
        FileMoves.claiming {
            if (target.exists() && !target.name.equals(file.name, ignoreCase = true)) {
                throw LinkError(BUSY, "${target.name} is already there")
            }
            if (!file.renameTo(target)) throw LinkError(FAILED, "Could not rename ${file.name}")
        }
        scan(context, file, target)
        return entry(target).toString()
    }

    /**
     * [path], whole by now, takes [name] in its own folder; what has that name
     * goes to the [trash]. How a computer replaces a file: the new one lands
     * under a free name first, so a transfer that fails or stops costs nothing.
     */
    fun replace(context: Context, trash: FilesTrash, path: String, name: String): JSONObject {
        val file = changeable(context, path)
        val target = File(file.parentFile, plainName(name))
        if (target.name.equals(file.name, ignoreCase = true)) return JSONObject(rename(context, path, name))
        if (trash.holds(file) || trash.holds(target)) throw LinkError(DENIED, "The Trash cannot be changed like that")
        if (target.exists()) changeable(context, target.path)
        if (!trash.replace(file, target)) throw LinkError(FAILED, "Could not replace ${target.name}")
        scan(context, file, target)
        return entry(target)
    }

    fun delete(context: Context, paths: Array<String>): Int {
        val roots = rootFiles(context)
        val files = paths.map { changeable(context, it, roots) }
        var removed = 0
        files.forEach { file ->
            if (file.deleteRecursively()) removed++
            scan(context, file)
        }
        return removed
    }

    /**
     * [paths] into the folder [to]: a rename on the same storage, else a copy
     * and then a delete. A name that is taken there counts up ("photo (1).jpg"),
     * so nothing is ever written over. Everything is checked before anything moves.
     */
    fun move(context: Context, paths: List<String>, to: String): JSONObject {
        val roots = rootFiles(context)
        val dir = folder(context, to, roots)
        val files = paths.map { changeable(context, it, roots) }
        if (files.any { FileMoves.holds(it, dir) }) throw LinkError(FAILED, "A folder can't go inside itself")
        val entries = JSONArray()
        var failed = 0
        files.forEach { file ->
            if (file.parentFile?.path == dir.path) {
                entries.put(entry(file))
                return@forEach
            }
            val target = FileMoves.move(file, dir, copy = SafePaths.rootOf(roots, file) != SafePaths.rootOf(roots, dir))
            if (target != null) {
                scan(context, file, target)
                entries.put(entry(target))
            } else {
                failed++
            }
        }
        if (failed == files.size && failed > 0) throw LinkError(FAILED, if (failed == 1) "Could not move ${files[0].name}" else "Could not move them")
        return JSONObject().put("entries", entries).put("failed", failed)
    }

    /** Android 11+ indexes plain file changes itself; older versions need a scan to update the gallery. */
    fun scan(context: Context, vararg files: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return
        MediaScannerConnection.scanFile(context, files.map { it.path }.toTypedArray(), null, null)
    }
}

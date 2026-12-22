package com.vkpdeveloper.ftw.link.phone

import com.vkpdeveloper.ftw.link.LinkError
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * The Trash a computer's file manager deletes into. It is a hidden folder at
 * the top of each storage, so putting something in it (or back) is a rename:
 * instant, and nothing is copied. Each thing sits in a folder of its own:
 *
 *     .calmos-trash/<id>/info.json   where it was and when it was deleted
 *     .calmos-trash/<id>/item/<name> the file or folder itself
 *
 * What has been in it for [KEEP_MS] is deleted for good.
 */
class FilesTrash(private val roots: List<File>, private val now: () -> Long = System::currentTimeMillis) {
    /** [file] is where it is kept now, [path] where it was. */
    class Item(val id: String, val path: String, val deleted: Long, val file: File) {
        /** An `entry` as the computer lists it: the name and path it had, with its `id` and when it was `deleted`. */
        fun json(): JSONObject = FilesStore.entry(file).put("path", path).put("id", id).put("deleted", deleted)
    }

    private fun folder(root: File) = File(root, FOLDER)

    /** Whether [file] is the Trash or something in it. */
    fun holds(file: File): Boolean = roots.any { FileMoves.holds(folder(canonical(it)), file) }

    /** Moves [file], already resolved, to the Trash of its own storage. Null when Android won't let it go. */
    fun put(file: File): Item? {
        val root = SafePaths.rootOf(roots, file) ?: return null
        val trash = folder(canonical(root))
        val at = now()
        val id = "$at-${UUID.randomUUID().toString().take(8)}"
        val slot = File(trash, id)
        val kept = File(File(slot, ITEM), file.name)
        val written = runCatching {
            if (!kept.parentFile!!.mkdirs()) return@runCatching false
            // Keeps the gallery out of it on phones that scan hidden folders.
            File(trash, ".nomedia").createNewFile()
            File(slot, INFO).writeText(JSONObject().put("path", file.path).put("deleted", at).toString())
            true
        }.getOrDefault(false)
        if (!written || !file.renameTo(kept)) {
            slot.deleteRecursively()
            return null
        }
        return Item(id, file.path, at, kept)
    }

    /**
     * [file] takes the name of [target] beside it, and what has that name goes
     * to the Trash first. False when either could not be done: then [target]
     * is back as it was and [file] keeps its own name.
     */
    fun replace(file: File, target: File): Boolean = FileMoves.claiming {
        val old = if (target.exists()) put(target) ?: return@claiming false else null
        if (file.renameTo(target)) return@claiming true
        old?.let { restore(it.id) }
        false
    }

    /** Everything in the Trash, the last deleted first. */
    fun list(): List<Item> = roots.flatMap { root ->
        folder(canonical(root)).listFiles().orEmpty().filter(::own).mapNotNull(::read)
    }.sortedByDescending { it.deleted }

    private fun read(slot: File): Item? {
        val info = runCatching { JSONObject(File(slot, INFO).readText()) }.getOrNull() ?: return null
        val kept = File(slot, ITEM).listFiles()?.firstOrNull() ?: return null
        val path = info.optString("path").ifEmpty { return null }
        return Item(slot.name, path, info.optLong("deleted"), kept)
    }

    private fun slot(id: String): File? =
        id.takeIf { ID.matches(it) }?.let { roots.map { root -> File(folder(canonical(root)), id) }.firstOrNull(::own) }

    /** Whether [slot] is one [put] made. Anything else someone keeps in that folder is not ours to delete. */
    private fun own(slot: File): Boolean = ID.matches(slot.name) && File(slot, INFO).isFile

    /**
     * Puts [id] back where it was, making its folder again if that is gone,
     * under a name that counts up if something else has taken it. Where it is
     * now, or null when it could not go back.
     */
    fun restore(id: String): File? {
        val slot = slot(id) ?: throw LinkError("not_found", "That is not in the Trash any more")
        val item = read(slot) ?: throw LinkError("not_found", "That is not in the Trash any more")
        // The note is a file others can write: its path goes through the same door as a computer's.
        val to = SafePaths.resolve(roots, item.path) ?: return null
        if (holds(to)) return null
        val dir = to.parentFile ?: return null
        if (SafePaths.rootOf(roots, dir) == null || !(dir.isDirectory || dir.mkdirs())) return null
        val copy = SafePaths.rootOf(roots, slot) != SafePaths.rootOf(roots, dir)
        val target = FileMoves.move(item.file, dir, copy, to.name) ?: return null
        slot.deleteRecursively()
        return target
    }

    /** Deletes [ids], or everything, for good. How many went. */
    fun empty(ids: List<String>? = null): Int {
        if (ids != null) return ids.mapNotNull(::slot).count { it.deleteRecursively() }
        return roots.sumOf { root -> folder(canonical(root)).listFiles().orEmpty().filter(::own).count { it.deleteRecursively() } }
    }

    /** Deletes what has been in the Trash for [KEEP_MS]. */
    fun expire() {
        val old = now() - KEEP_MS
        list().filter { it.deleted in 1 until old }.forEach { slot(it.id)?.deleteRecursively() }
    }

    private fun canonical(root: File): File = runCatching { root.canonicalFile }.getOrDefault(root)

    companion object {
        const val FOLDER = ".calmos-trash"
        const val KEEP_MS = 30L * 24 * 60 * 60 * 1000
        private const val INFO = "info.json"
        private const val ITEM = "item"
        private val ID = Regex("[0-9]+-[0-9a-f]{8}")
    }
}

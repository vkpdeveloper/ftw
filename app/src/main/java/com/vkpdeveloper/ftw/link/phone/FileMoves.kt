package com.vkpdeveloper.ftw.link.phone

import java.io.File

/** Moving a file or folder on disk. Plain files, so it tests without a phone. */
object FileMoves {
    private val names = Any()

    /** Whether [dir] is [file] itself or somewhere inside it. */
    fun holds(file: File, dir: File): Boolean = dir.path == file.path || dir.path.startsWith("${file.path}/")

    /** Runs [take], which finds a free name and takes it. One at a time, so two requests never take the same one. */
    fun <T> claiming(take: () -> T): T = synchronized(names) { take() }

    /**
     * [from] into [dir] as [name], or as "name (1)" and so on when that is
     * taken: nothing is ever written over. [copy]: they are on different
     * storage, where a rename can't work, so it is copied whole and only then
     * deleted. Where it is now, or null on a failure. Then [from] is as it was
     * and nothing of it is in [dir], but for a folder Android let go only in
     * part, whose copy stays.
     */
    fun move(from: File, dir: File, copy: Boolean, name: String = from.name): File? {
        val to = claiming {
            val free = File(dir, SafePaths.freeName(name) { File(dir, it).exists() })
            // A copy takes its name by making the file, and fills it without holding up other requests.
            if (if (copy) make(from, free) else from.renameTo(free)) free else null
        } ?: return null
        if (!copy) return to
        if (!runCatching { fill(from, to) }.getOrDefault(false)) {
            to.deleteRecursively()
            return null
        }
        if (from.deleteRecursively()) return to
        if (from.isFile) to.delete()
        return null
    }

    /** An empty [to] of the same kind as [like]. False when there is something by that name. */
    private fun make(like: File, to: File): Boolean = runCatching { if (like.isDirectory) to.mkdir() else to.createNewFile() }.getOrDefault(false)

    private fun fill(from: File, to: File): Boolean {
        val time = from.lastModified()
        if (from.isDirectory) {
            val inside = from.listFiles() ?: return false
            if (!inside.all { child -> File(to, child.name).let { make(child, it) && fill(child, it) } }) return false
        } else {
            from.inputStream().use { input -> to.outputStream().use { input.copyTo(it, 256 * 1024) } }
            // Written to in the meantime: the copy may not have it all.
            if (to.length() != from.length() || from.lastModified() != time) return false
        }
        to.setLastModified(time)
        return true
    }
}

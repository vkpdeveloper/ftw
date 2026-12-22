package com.vkpdeveloper.ftw.link.phone

import java.io.File

/** Moving a file or folder on disk. Plain files, so it tests without a phone. */
object FileMoves {
    /** Whether [dir] is [file] itself or somewhere inside it. */
    fun holds(file: File, dir: File): Boolean = dir.path == file.path || dir.path.startsWith("${file.path}/")

    /**
     * [from] to the free path [to]. [copy]: they are on different storage,
     * where a rename can't work, so it is copied whole and only then deleted.
     * On a failure [from] is as it was and nothing is left at [to].
     */
    fun move(from: File, to: File, copy: Boolean): Boolean {
        if (to.exists()) return false
        if (!copy) return from.renameTo(to)
        if (!runCatching { copyWhole(from, to) }.getOrDefault(false)) {
            to.deleteRecursively()
            return false
        }
        from.deleteRecursively()
        return true
    }

    private fun copyWhole(from: File, to: File): Boolean {
        if (from.isDirectory) {
            if (!to.mkdir()) return false
            val inside = from.listFiles() ?: return false
            if (!inside.all { copyWhole(it, File(to, it.name)) }) return false
        } else {
            from.inputStream().use { input -> to.outputStream().use { input.copyTo(it, 256 * 1024) } }
            if (to.length() != from.length()) return false
        }
        to.setLastModified(from.lastModified())
        return true
    }
}

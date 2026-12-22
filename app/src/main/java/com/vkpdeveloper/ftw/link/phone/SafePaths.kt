package com.vkpdeveloper.ftw.link.phone

import java.io.File

/**
 * The only door from a computer's path to a real file. Paths are resolved
 * (`..`, `.` and symlinks) before the check, so neither can step out of the
 * shared storage roots into /data or anywhere else.
 */
object SafePaths {
    /** [path] as a file inside one of [roots], or null. */
    fun resolve(roots: List<File>, path: String): File? {
        if (path.isEmpty() || '\u0000' in path || !path.startsWith("/")) return null
        val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        return file.takeIf { candidate -> roots.any { inside(it, candidate) } }
    }

    /** True when [file] is one of [roots] itself, which may be listed but never renamed or deleted. */
    fun isRoot(roots: List<File>, file: File): Boolean = roots.any { canonical(it) == file.path }

    /** The one of [roots] that [file] (already resolved) is in, or null. The longest wins, should one sit inside another. */
    fun rootOf(roots: List<File>, file: File): File? = roots.filter { inside(it, file) }.maxByOrNull { canonical(it).length }

    /** A plain file name: no separators, not `.` or `..`, at most 255 bytes. Null when unusable. */
    fun name(raw: String): String? {
        val name = raw.trim()
        if (name.isEmpty() || name == "." || name == "..") return null
        if ('/' in name || '\u0000' in name) return null
        if (name.toByteArray(Charsets.UTF_8).size > 255) return null
        return name
    }

    /** "photo.jpg", then "photo (1).jpg" and so on, until [taken] says no. */
    fun freeName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val stem = name.substring(0, dot)
        val ext = name.substring(dot)
        var n = 1
        while (taken("$stem ($n)$ext")) n++
        return "$stem ($n)$ext"
    }

    private fun canonical(root: File): String = runCatching { root.canonicalPath }.getOrDefault(root.path)

    private fun inside(root: File, file: File): Boolean {
        val base = canonical(root).trimEnd('/')
        return base.isNotEmpty() && (file.path == base || file.path.startsWith("$base/"))
    }
}

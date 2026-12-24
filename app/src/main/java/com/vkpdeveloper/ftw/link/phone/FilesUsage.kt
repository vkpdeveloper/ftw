package com.vkpdeveloper.ftw.link.phone

import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.PriorityQueue

/**
 * `files.usage`: what takes the space in a folder. It walks every file under
 * it once, so on a full phone it takes a while; [LIMIT_MS] caps it, and what
 * it had by then comes back marked `partial`.
 */
object FilesUsage {
    const val LIMIT_MS = 90_000L
    private const val ITEMS = 100
    private const val BIGGEST = 60

    class Sized(val file: File, val size: Long, val files: Int)

    /** [items]: what is directly in the folder, [biggest]: single files anywhere under it; both biggest first. */
    class Usage(val total: Long, val items: List<Sized>, val biggest: List<Sized>, val trash: Long, val partial: Boolean)

    internal class ItemRanking(private val limit: Int) {
        private class Entry(val item: Sized, val index: Int)
        private val top = PriorityQueue<Entry>(compareBy<Entry> { it.item.size }.thenByDescending { it.index })
        private var index = 0

        fun add(item: Sized) {
            val order = index++
            if (top.size < limit) top.add(Entry(item, order))
            else if (item.size > top.peek()!!.item.size) {
                top.poll()
                top.add(Entry(item, order))
            }
        }

        fun sorted(): List<Sized> = top.sortedWith(compareByDescending<Entry> { it.item.size }.thenBy { it.index }).map { it.item }
    }

    fun of(dir: File, isTrash: (File) -> Boolean, limitMs: Long = LIMIT_MS, clock: () -> Long = System::nanoTime): Usage {
        val end = clock() + limitMs * 1_000_000
        val top = PriorityQueue<Sized>(compareBy { it.size })
        var trash = 0L
        var total = 0L
        var partial = false
        val items = ItemRanking(ITEMS)
        for (child in dir.listFiles().orEmpty()) {
            val inTrash = isTrash(child)
            var size = 0L
            var files = 0
            val whole = walk(child, { clock() < end }) { file, bytes ->
                size += bytes
                files++
                if (!inTrash && (top.size < BIGGEST || bytes > top.peek()!!.size)) {
                    top += Sized(file, bytes, 1)
                    if (top.size > BIGGEST) top.poll()
                }
            }
            if (!whole) partial = true
            if (inTrash) trash += size else {
                total += size
                items.add(Sized(child, size, files))
            }
            if (partial) break
        }
        return Usage(
            total = total,
            items = items.sorted(),
            biggest = top.sortedByDescending { it.size },
            trash = trash,
            partial = partial,
        )
    }

    /** Every file under [file], or itself, with its size. Links aren't followed and what can't be read is passed over. False when [more] ended it. */
    private fun walk(file: File, more: () -> Boolean, each: (File, Long) -> Unit): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            for (f in file.walkTopDown()) {
                if (!more()) return false
                if (f.isFile) each(f, f.length())
            }
            return true
        }
        var whole = true
        Files.walkFileTree(
            file.toPath(),
            object : SimpleFileVisitor<Path>() {
                private fun next(): FileVisitResult {
                    if (more()) return FileVisitResult.CONTINUE
                    whole = false
                    return FileVisitResult.TERMINATE
                }

                override fun preVisitDirectory(path: Path, attrs: BasicFileAttributes) = next()

                override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult = next().also {
                    if (whole && attrs.isRegularFile) each(path.toFile(), attrs.size())
                }

                override fun visitFileFailed(path: Path, error: IOException) = next()

                override fun postVisitDirectory(path: Path, error: IOException?) = FileVisitResult.CONTINUE
            },
        )
        return whole
    }

    fun json(dir: File, usage: Usage): JSONObject {
        fun list(from: List<Sized>) = JSONArray().apply {
            from.forEach { put(FilesStore.entry(it.file).put("size", it.size).put("files", it.files)) }
        }
        return JSONObject()
            .put("path", dir.path)
            .put("total", usage.total)
            .put("items", list(usage.items))
            .put("biggest", list(usage.biggest))
            .put("trash", usage.trash)
            .apply { if (usage.partial) put("partial", true) }
    }
}

package com.vkpdeveloper.ftw.index

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.vkpdeveloper.ftw.storage.FtwRoot
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * One searchable piece of the user's own text: a log entry, a report
 * paragraph, a memory, a saved link's summary or a screenshot's words.
 * [source] is [IndexSource]'s id; [ref] points back at the thing (a file
 * path, a link id, an image uri).
 */
@Fts4(notIndexed = ["source", "ref", "at"])
@Entity(tableName = "docs")
data class IndexDoc(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Int = 0,
    val source: String,
    val ref: String,
    val title: String,
    val body: String,
    val at: Long,
)

enum class IndexSource(val id: String) { FILE("file"), LINK("link"), SCREENSHOT("screenshot") }

@Dao
interface IndexDao {
    @Insert
    suspend fun insert(docs: List<IndexDoc>)

    @Query("SELECT rowid, * FROM docs WHERE docs MATCH :match ORDER BY at DESC LIMIT :limit")
    suspend fun search(match: String, limit: Int): List<IndexDoc>

    @Query("DELETE FROM docs WHERE source = :source")
    suspend fun clear(source: String)

    @Query("DELETE FROM docs WHERE source = :source AND ref = :ref")
    suspend fun delete(source: String, ref: String)

    @Query("SELECT COUNT(*) FROM docs WHERE source = :source AND ref = :ref")
    suspend fun count(source: String, ref: String): Int
}

@Database(entities = [IndexDoc::class], version = 1, exportSchema = false)
abstract class IndexDatabase : RoomDatabase() {
    abstract fun dao(): IndexDao

    companion object {
        @Volatile private var instance: IndexDatabase? = null

        fun get(context: Context): IndexDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(context.applicationContext, IndexDatabase::class.java, "personal_index.db")
                    // Everything here is rebuilt from files, links and screenshots the user still has.
                    .fallbackToDestructiveMigration(true)
                    .build()
                    .also { instance = it }
            }
    }
}

/** Pure text work for the index, kept apart so it can be tested without a phone. */
object IndexText {
    /** Same name MemoryRepository writes. */
    private const val MEMORY_FILE = "memory.md"
    private const val CHUNK = 500
    private val WORD = Regex("""[\p{L}\p{N}]{2,}""")
    private val STOP = setOf("the", "and", "for", "what", "when", "where", "did", "was", "my", "me", "is", "in", "on", "of", "to", "a", "about", "do", "does", "have", "how", "i")
    private val day = SimpleDateFormat("d MMM", Locale.US)

    /** Words to look for, lowercased, without filler. */
    fun terms(query: String): List<String> =
        WORD.findAll(query.lowercase()).map { it.value }.filter { it !in STOP }.distinct().take(8).toList()

    /** FTS MATCH text: every word as a prefix ("pune*"), all of them or any of them. */
    fun match(terms: List<String>, all: Boolean): String? =
        terms.takeIf { it.isNotEmpty() }?.joinToString(if (all) " " else " OR ") { "$it*" }

    /** About [width] characters around the first word found, on one line. */
    fun snippet(body: String, terms: List<String>, width: Int = 160): String {
        val flat = body.replace(Regex("\\s+"), " ").trim()
        if (flat.length <= width) return flat
        val lower = flat.lowercase()
        val hit = terms.map { lower.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: 0
        val start = (hit - width / 3).coerceIn(0, flat.length - width)
        val piece = flat.substring(start, start + width).trim()
        return (if (start > 0) "..." else "") + piece + (if (start + width < flat.length) "..." else "")
    }

    /**
     * A root file as index pieces. Log lines (`logs/<kind>/…jsonl`) become
     * one piece each, titled "journal, 12 Oct"; other text splits by
     * paragraph into pieces of about [CHUNK] characters.
     */
    fun docs(path: String, text: String, modified: Long): List<IndexDoc> {
        val parts = path.split('/')
        if (parts.firstOrNull() == "logs" && path.endsWith(".jsonl")) {
            val kind = parts.getOrNull(1).orEmpty()
            return text.lineSequence().mapNotNull { line ->
                val json = runCatching { JSONObject(line) }.getOrNull() ?: return@mapNotNull null
                val words = listOfNotNull(
                    json.optString("note").takeIf(String::isNotBlank),
                    json.optString("exercise").takeIf(String::isNotBlank),
                    json.opt("value")?.toString()?.takeIf { it.isNotBlank() && it != "null" },
                ).joinToString(" ")
                if (words.isBlank()) return@mapNotNull null
                val at = runCatching { iso.parse(json.optString("at").take(19))?.time }.getOrNull() ?: modified
                IndexDoc(source = IndexSource.FILE.id, ref = path, title = "$kind, ${day.format(at)}", body = words, at = at)
            }.toList()
        }
        val title = when {
            path == MEMORY_FILE -> "memory"
            else -> parts.last().substringBeforeLast('.').replace('-', ' ')
        }
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        text.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }.forEach { para ->
            if (current.isNotEmpty() && current.length + para.length > CHUNK) {
                chunks += current.toString()
                current.clear()
            }
            if (current.isNotEmpty()) current.append("\n\n")
            current.append(para)
        }
        if (current.isNotEmpty()) chunks += current.toString()
        return chunks.map { IndexDoc(source = IndexSource.FILE.id, ref = path, title = title, body = it, at = modified) }
    }

    /** Root files worth reading: the user's words, not settings, money data or chat history. */
    fun wanted(path: String): Boolean {
        val top = path.substringBefore('/')
        return when {
            path == MEMORY_FILE -> true
            top == "logs" -> path.endsWith(".jsonl") || path.endsWith(".md") || path.endsWith(".txt")
            top == "reports" || top == "notes" -> path.endsWith(".md") || path.endsWith(".txt")
            else -> false
        }
    }

    private val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
}

/**
 * N05: a local keyword index over the user's own text. Nothing leaves the
 * phone; the index is a cache that can always be rebuilt. Root files are
 * re-read when a search finds the index older than [FILES_STALE_MS].
 */
object PersonalIndex {
    private const val FILES_STALE_MS = 15 * 60_000L
    private const val MAX_FILE_BYTES = 256 * 1024
    private const val MAX_FILES = 400
    private val filesLock = Mutex()
    @Volatile private var filesAt = 0L

    data class Hit(val doc: IndexDoc, val snippet: String)

    suspend fun search(context: Context, query: String, sources: Set<IndexSource>? = null, limit: Int = 8): List<Hit> =
        withContext(Dispatchers.IO) {
            if (sources == null || IndexSource.FILE in sources) refreshFilesIfStale(context)
            val terms = IndexText.terms(query)
            val dao = IndexDatabase.get(context).dao()
            val wanted = sources?.map { it.id }?.toSet()
            suspend fun run(all: Boolean): List<IndexDoc> {
                val match = IndexText.match(terms, all) ?: return emptyList()
                return runCatching { dao.search(match, limit * 4) }.getOrDefault(emptyList())
                    .filter { wanted == null || it.source in wanted }
            }
            val found = run(all = true).ifEmpty { if (terms.size > 1) run(all = false) else emptyList() }
            found.take(limit).map { Hit(it, IndexText.snippet(it.body, terms)) }
        }

    suspend fun put(context: Context, source: IndexSource, ref: String, title: String, body: String, at: Long) =
        withContext(Dispatchers.IO) {
            val dao = IndexDatabase.get(context).dao()
            dao.delete(source.id, ref)
            if (body.isNotBlank()) dao.insert(listOf(IndexDoc(source = source.id, ref = ref, title = title, body = body, at = at)))
        }

    suspend fun remove(context: Context, source: IndexSource, ref: String) =
        withContext(Dispatchers.IO) { IndexDatabase.get(context).dao().delete(source.id, ref) }

    suspend fun has(context: Context, source: IndexSource, ref: String): Boolean =
        withContext(Dispatchers.IO) { IndexDatabase.get(context).dao().count(source.id, ref) > 0 }

    suspend fun refreshFilesIfStale(context: Context, now: Long = System.currentTimeMillis()) {
        if (now - filesAt < FILES_STALE_MS) return
        filesLock.withLock {
            if (now - filesAt < FILES_STALE_MS) return
            val root = FtwRoot.readableDir(context) ?: return
            val docs = mutableListOf<IndexDoc>()
            walk(root, "", depth = 0).take(MAX_FILES).forEach { (path, file) ->
                if (file.length() > MAX_FILE_BYTES) return@forEach
                val text = runCatching {
                    context.contentResolver.openInputStream(file.uri)?.use { it.readBytes().decodeToString() }
                }.getOrNull() ?: return@forEach
                docs += IndexText.docs(path, text, file.lastModified())
            }
            val dao = IndexDatabase.get(context).dao()
            dao.clear(IndexSource.FILE.id)
            dao.insert(docs)
            filesAt = now
        }
    }

    private fun walk(dir: DocumentFile, prefix: String, depth: Int): Sequence<Pair<String, DocumentFile>> = sequence {
        for (child in dir.listFiles()) {
            val name = child.name ?: continue
            val path = prefix + name
            if (child.isDirectory) {
                if (depth < 3 && (depth > 0 || name in setOf("logs", "reports", "notes"))) yieldAll(walk(child, "$path/", depth + 1))
            } else if (IndexText.wanted(path)) {
                yield(path to child)
            }
        }
    }
}

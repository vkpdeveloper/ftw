package com.vkpdeveloper.ftw.offers

import android.app.PendingIntent
import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** One notification the filter looked at today. */
data class OfferEntry(
    val key: String,
    val appLabel: String,
    val notice: OfferNotice,
    val held: Boolean,
    val postTime: Long,
)

/**
 * Today's notifications from the apps the filter covers, newest first, for
 * the Offers page. Notification text is kept only here: in memory and in a
 * small private file outside every backup, and anything from before today is
 * dropped. Content intents can't be saved, so after FTW restarts older rows
 * can no longer be opened.
 */
object OffersToday {

    private const val FILE = "offers_today.json"
    private const val MAX_ENTRIES = 100

    private val state = MutableStateFlow<List<OfferEntry>>(emptyList())
    private val intents = ConcurrentHashMap<String, PendingIntent>()
    private val writer = Executors.newSingleThreadScheduledExecutor()
    private var pendingWrite: ScheduledFuture<*>? = null

    /** A burst of posts rewrites the file once. */
    private const val WRITE_DELAY_MS = 2_000L

    @Volatile
    private var loaded = false

    fun entries(context: Context): StateFlow<List<OfferEntry>> {
        ensureLoaded(context)
        dropOld(context)
        return state
    }

    fun intent(key: String): PendingIntent? = intents[key]

    /**
     * A repost of the same notification replaces its row. Runs on the writer
     * thread: it comes from the notification listener's main thread, and the
     * first one of a process reads the file.
     */
    fun record(context: Context, entry: OfferEntry, intent: PendingIntent?) {
        val app = context.applicationContext
        writer.execute {
            ensureLoaded(app)
            if (intent != null) intents[entry.key] = intent else intents.remove(entry.key)
            update(app) { list -> (listOf(entry) + list.filterNot { it.key == entry.key }).take(MAX_ENTRIES) }
        }
    }

    fun setHeld(context: Context, key: String, held: Boolean) {
        update(context) { list -> list.map { if (it.key == key) it.copy(held = held) else it } }
    }

    fun clear(context: Context) {
        intents.clear()
        update(context) { emptyList() }
    }

    private fun dropOld(context: Context) {
        val start = startOfToday()
        if (state.value.any { it.postTime < start }) update(context) { it }
    }

    @Synchronized
    private fun update(context: Context, change: (List<OfferEntry>) -> List<OfferEntry>) {
        ensureLoaded(context)
        val start = startOfToday()
        val next = change(state.value).filter { it.postTime >= start }
        state.value = next
        intents.keys.retainAll(next.map { it.key }.toSet())
        val file = file(context)
        pendingWrite?.cancel(false)
        pendingWrite = writer.schedule({ write(file, next) }, WRITE_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    private fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        val start = startOfToday()
        state.value = read(file(context)).filter { it.postTime >= start }
    }

    private fun file(context: Context) = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE))

    private fun read(file: AtomicFile): List<OfferEntry> = runCatching {
        val array = JSONArray(String(file.readFully()))
        (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(::entryFromJson) }
    }.getOrDefault(emptyList())

    private fun write(file: AtomicFile, list: List<OfferEntry>) {
        if (list.isEmpty()) {
            file.delete()
            return
        }
        val out = runCatching { file.startWrite() }.getOrNull() ?: return
        runCatching {
            out.write(JSONArray().apply { list.forEach { put(entryToJson(it)) } }.toString().toByteArray())
            file.finishWrite(out)
        }.onFailure { file.failWrite(out) }
    }

    private fun entryToJson(entry: OfferEntry) = JSONObject()
        .put("key", entry.key)
        .put("app", entry.appLabel)
        .put("package", entry.notice.pkg)
        .put("channel", entry.notice.channelId.orEmpty())
        .put("category", entry.notice.category.orEmpty())
        .put("title", entry.notice.title)
        .put("text", entry.notice.text)
        .put("held", entry.held)
        .put("time", entry.postTime)

    private fun entryFromJson(json: JSONObject): OfferEntry? {
        val key = json.optString("key").takeIf { it.isNotBlank() } ?: return null
        return OfferEntry(
            key = key,
            appLabel = json.optString("app"),
            notice = OfferNotice(
                pkg = json.optString("package"),
                channelId = json.optString("channel").takeIf { it.isNotBlank() },
                category = json.optString("category").takeIf { it.isNotBlank() },
                title = json.optString("title"),
                text = json.optString("text"),
            ),
            held = json.optBoolean("held"),
            postTime = json.optLong("time"),
        )
    }

    private fun startOfToday(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}

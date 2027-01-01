package com.vkpdeveloper.ftw.ranker

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import androidx.annotation.VisibleForTesting
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.SearchMatcher
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Calendar

/** What was typed and which row the pick sat in (0 = right above the search bar). */
data class SearchPick(val query: String, val row: Int)

/**
 * Search's usage counts: what you open, when, after what, and what you typed
 * first (three letters at most). Loaded once per process and kept in memory;
 * every write goes to Room on this object's own scope, so it finishes even
 * though the drawer closes the moment something opens.
 */
object UsageStore {
    private const val LEGACY_WEIGHTS = "neural_ranker_weights.bin"
    private const val LEGACY_PREFS = "neural_ranker"

    /** Pure app state: when the system's app-usage events were last read (S13). */
    private const val STATE_PREFS = "search_usage"
    private const val EVENTS_READ_AT = "events_read_at"

    /** Old lifetime counts come in worth about two weeks of launches, so new habits still win. */
    private const val LEGACY_TOTAL = 300.0

    /** An app opened from outside FTW counts half: FTW can't tell a glance from a real open. */
    private const val OTHER_OPEN = 0.5

    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** FTW's own launch shows up as an event right after it; don't count it twice. */
    private const val SAME_OPEN_MS = 5_000L
    private const val FIRST_EVENTS_MS = 7L * DAY_MS
    private const val FORGET_AFTER_MS = 120L * DAY_MS

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** Guarded by [lock]. */
    private var memory: Memory? = null

    /** What [snapshot] last returned, with the never-suggest ids it left out. Null once the counts were replaced. */
    @Volatile private var lastRead: Pair<Set<String>, UsageSnapshot>? = null

    private class Memory(
        val usage: HashMap<String, Usage>,
        val after: HashMap<String, HashMap<String, After>>,
        val prefixes: HashMap<String, HashMap<String, Prefix>>,
        val hits: HashMap<Int, SearchHits>,
    ) {
        /** The last thing opened, which the after-last signal starts from. */
        fun lastId(): String? = usage.values.maxByOrNull { it.lastAt }?.itemId
    }

    /** The counts faded to [now], ready to rank with. Empty when learning is off. */
    suspend fun snapshot(context: Context, now: Long = System.currentTimeMillis()): UsageSnapshot {
        val app = context.applicationContext
        val prefs = Prefs(app)
        if (!prefs.searchLearns) {
            lastRead = null
            return UsageSnapshot.EMPTY
        }
        val never = prefs.searchNeverSuggest
        return locked {
            val mem = load(app)
            importOtherOpens(app, mem, now)
            val bucket = hourBucket(now)
            val opens = HashMap<String, Double>(mem.usage.size)
            val hours = HashMap<String, Double>(mem.usage.size)
            for (u in mem.usage.values) {
                if (u.itemId in never) continue
                val f = Fade.factor(u.lastAt, now)
                opens[u.itemId] = u.opens * f
                hours[u.itemId] = u.hour(bucket) * f
            }
            val afterLast = HashMap<String, Double>()
            mem.lastId()?.let { mem.after[it] }?.values?.forEach { a ->
                if (a.next !in never) afterLast[a.next] = a.count * Fade.factor(a.lastAt, now)
            }
            val prefixes = mem.prefixes.mapValues { (_, row) ->
                row.values.filter { it.itemId !in never }.associate { it.itemId to it.count * Fade.factor(it.lastAt, now) }
            }
            UsageSnapshot(opens, listOf(hours, afterLast), prefixes).also { lastRead = never to it }
        }
    }

    /**
     * The counts as the last [snapshot] had them, without waiting: search ranks
     * its first results with these while the new ones load. Empty when there are
     * none, learning is off, or the never-suggest list changed since.
     */
    fun lastSnapshot(context: Context): UsageSnapshot {
        val (never, usage) = lastRead ?: return UsageSnapshot.EMPTY
        val prefs = Prefs(context.applicationContext)
        return if (prefs.searchLearns && prefs.searchNeverSuggest == never) usage else UsageSnapshot.EMPTY
    }

    /**
     * The one call every open goes through, from anywhere in FTW. [pick] is
     * set when it came from a search, so the typed letters and the row it sat
     * in are learned too.
     */
    fun recordOpen(context: Context, id: String, pick: SearchPick? = null): Job? {
        val app = context.applicationContext
        if (!Prefs(app).searchLearns) return null
        val at = System.currentTimeMillis()
        return scope.launch {
            lock.withLock {
                val mem = load(app)
                // Events up to now first, so this launch's own event, read
                // next time, finds this open and is skipped.
                importOtherOpens(app, mem, at)
                val dao = RankerDatabase.getInstance(app).usageDao()
                val (usage, after) = addOpen(mem, id, 1.0, at)
                dao.putUsage(listOf(usage))
                after?.let { dao.putAfter(listOf(it)) }
                if (pick != null) {
                    dao.putPrefixes(addPrefixes(mem, pick.query, id, at))
                    val letters = SearchMatcher.normalize(pick.query).length.coerceAtMost(UsageSnapshot.MAX_PREFIX)
                    val old = mem.hits[letters] ?: SearchHits(letters, 0, 0)
                    val hits = SearchHits(letters, old.picks + 1, old.firstRow + if (pick.row == 0) 1 else 0)
                    mem.hits[letters] = hits
                    dao.putHits(hits)
                }
            }
        }
    }

    /** A search closed without opening anything: its first letters stop pointing at one result so firmly. */
    fun recordGiveUp(context: Context, query: String): Job? {
        val app = context.applicationContext
        if (!Prefs(app).searchLearns || UsageSnapshot.prefixesOf(query).isEmpty()) return null
        val at = System.currentTimeMillis()
        return scope.launch {
            lock.withLock {
                val mem = load(app)
                RankerDatabase.getInstance(app).usageDao().putPrefixes(addPrefixes(mem, query, GIVE_UP, at))
            }
        }
    }

    /** Forgets everything search learned, old counters included. */
    suspend fun reset(context: Context) {
        val app = context.applicationContext
        locked {
            RankerDatabase.getInstance(app).usageDao().clearAll()
            removeLegacy(app)
            Prefs(app).takeLegacyUsageCounters()
            state(app).edit().putLong(EVENTS_READ_AT, System.currentTimeMillis()).apply()
            memory = null
            lastRead = null
        }
    }

    /** Picks and first-row picks per letters typed, for the debug card. */
    suspend fun hits(context: Context): List<SearchHits> = locked {
        load(context.applicationContext).hits.values.sortedBy { it.letters }
    }

    /** Every open and after-last count, faded to [now], for the assistant's usage tool. */
    suspend fun recent(context: Context, now: Long = System.currentTimeMillis()): Pair<List<Usage>, List<After>> =
        locked {
            val mem = load(context.applicationContext)
            val usage = mem.usage.values.map { u ->
                val f = Fade.factor(u.lastAt, now)
                u.copy(opens = u.opens * f, h0 = u.h0 * f, h1 = u.h1 * f, h2 = u.h2 * f, h3 = u.h3 * f, lastAt = now)
            }
            val after = mem.after.values.flatMap { it.values }.map { it.copy(count = it.count * Fade.factor(it.lastAt, now), lastAt = now) }
            usage to after
        }

    /** Opens and after-last counts as stored, for Drive backup. Typed letters stay on the phone. */
    suspend fun exportOpens(context: Context): Pair<List<Usage>, List<After>> = locked {
        val mem = load(context.applicationContext)
        mem.usage.values.toList() to mem.after.values.flatMap { it.values }
    }

    /** Replaces opens and after-last counts with a backup's. */
    suspend fun restoreOpens(context: Context, usage: List<Usage>, after: List<After>) {
        val app = context.applicationContext
        locked {
            load(app)
            RankerDatabase.getInstance(app).usageDao().replaceOpens(usage, after)
            memory = null
            lastRead = null
        }
    }

    /** Tests: drop what is held in memory and reopen the database next time. */
    @VisibleForTesting
    internal fun closeForTest() {
        memory = null
        lastRead = null
        RankerDatabase.closeForTest()
    }

    /** Off the main thread: the first load reads Room and deletes old files. */
    private suspend fun <T> locked(block: suspend () -> T): T = withContext(Dispatchers.IO) { lock.withLock { block() } }

    // ── Inside the lock ──────────────────────────────────────────────────────

    private suspend fun load(context: Context): Memory {
        memory?.let { return it }
        val dao = RankerDatabase.getInstance(context).usageDao()
        removeLegacy(context)
        val now = System.currentTimeMillis()
        val legacy = legacyRows(Prefs(context).takeLegacyUsageCounters(), Process.myUserHandle().hashCode(), now)
        if (legacy.isNotEmpty()) {
            val stored = dao.usage().associateBy { it.itemId }
            dao.putUsage(legacy.map { row -> stored[row.itemId]?.let { merge(it, row) } ?: row })
        }
        val forget = now - FORGET_AFTER_MS
        dao.dropUsageOlderThan(forget)
        dao.dropAfterOlderThan(forget)
        dao.dropPrefixesOlderThan(forget)
        val mem = Memory(
            usage = dao.usage().associateByTo(HashMap()) { it.itemId },
            after = HashMap<String, HashMap<String, After>>().also { map ->
                dao.after().forEach { map.getOrPut(it.prev) { HashMap() }[it.next] = it }
            },
            prefixes = HashMap<String, HashMap<String, Prefix>>().also { map ->
                dao.prefixes().forEach { map.getOrPut(it.prefix) { HashMap() }[it.itemId] = it }
            },
            hits = dao.hits().associateByTo(HashMap()) { it.letters },
        )
        memory = mem
        return mem
    }

    /** Adds [weight] opens of [id] at [at] and the after-last count from the previous open. */
    private fun addOpen(mem: Memory, id: String, weight: Double, at: Long): Pair<Usage, After?> {
        val prev = mem.lastId()
        val old = mem.usage[id] ?: Usage(id, 0.0, 0.0, 0.0, 0.0, 0.0, at)
        // Stored counts and the new open, both faded to the later of the two times.
        val lastAt = maxOf(old.lastAt, at)
        val keep = Fade.factor(old.lastAt, lastAt)
        val add = weight * Fade.factor(at, lastAt)
        val bucket = hourBucket(at)
        val faded = Usage(id, old.opens * keep + add, old.h0 * keep, old.h1 * keep, old.h2 * keep, old.h3 * keep, lastAt)
        val usage = faded.withHour(bucket, faded.hour(bucket) + add)
        mem.usage[id] = usage
        val after = if (prev != null && prev != id) {
            val row = mem.after.getOrPut(prev) { HashMap() }
            val stored = row[id]
            val (count, lastAt) = if (stored == null) weight to at else fadeAdd(stored.count, stored.lastAt, weight, at)
            After(prev, id, count, lastAt).also { row[id] = it }
        } else null
        return usage to after
    }

    private fun addPrefixes(mem: Memory, query: String, id: String, at: Long): List<Prefix> =
        UsageSnapshot.prefixesOf(query).map { prefix ->
            val row = mem.prefixes.getOrPut(prefix) { HashMap() }
            val stored = row[id]
            val (count, lastAt) = if (stored == null) 1.0 to at else fadeAdd(stored.count, stored.lastAt, 1.0, at)
            Prefix(prefix, id, count, lastAt).also { row[id] = it }
        }

    /**
     * When usage access is on, adds apps brought to the front since the last
     * read (from a notification, recents, another app) at half weight. Only
     * foreground switches count, FTW itself and its own launches are skipped.
     */
    private suspend fun importOtherOpens(context: Context, mem: Memory, now: Long) {
        val prefs = Prefs(context)
        if (!prefs.searchCountsAllOpens || !PermissionStatus.isUsageStatsGranted(context)) return
        val state = state(context)
        val from = state.getLong(EVENTS_READ_AT, 0L).takeIf { it > 0L } ?: (now - FIRST_EVENTS_MS)
        if (now <= from) return
        val manager = context.getSystemService(UsageStatsManager::class.java) ?: return
        val events = runCatching { manager.queryEvents(from, now) }.getOrNull() ?: return
        val launchable = HashMap<String, Boolean>()
        val user = Process.myUserHandle().hashCode()
        val usage = ArrayList<Usage>()
        val after = ArrayList<After>()
        val event = UsageEvents.Event()
        var front: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            @Suppress("DEPRECATION")
            if (event.eventType != UsageEvents.Event.MOVE_TO_FOREGROUND) continue
            val pkg = event.packageName ?: continue
            if (pkg == front) continue
            front = pkg
            if (pkg == context.packageName) continue
            val isApp = launchable.getOrPut(pkg) { context.packageManager.getLaunchIntentForPackage(pkg) != null }
            if (!isApp) continue
            val id = UsageIds.app(pkg, user)
            val at = event.timeStamp
            val last = mem.usage[id]?.lastAt
            if (last != null && at - last in 0..SAME_OPEN_MS) continue
            val (u, a) = addOpen(mem, id, OTHER_OPEN, at)
            usage += u
            a?.let { after += it }
        }
        state.edit().putLong(EVENTS_READ_AT, now).apply()
        if (usage.isEmpty()) return
        val dao = RankerDatabase.getInstance(context).usageDao()
        dao.putUsage(usage.associateBy { it.itemId }.values.toList())
        dao.putAfter(after.associateBy { it.prev to it.next }.values.toList())
    }

    private fun removeLegacy(context: Context) {
        context.filesDir.resolve(LEGACY_WEIGHTS).delete()
        context.deleteSharedPreferences(LEGACY_PREFS)
    }

    private fun state(context: Context) = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)

    // ── Pure helpers ─────────────────────────────────────────────────────────

    /** The prefix id for a search closed without a pick. */
    const val GIVE_UP = ""

    fun hourBucket(at: Long): Int =
        Calendar.getInstance().apply { timeInMillis = at }.get(Calendar.HOUR_OF_DAY) / 6

    /** [old] stored at [oldAt] plus [weight] at [at], as of the later of the two. */
    private fun fadeAdd(old: Double, oldAt: Long, weight: Double, at: Long): Pair<Double, Long> {
        val lastAt = maxOf(oldAt, at)
        return old * Fade.factor(oldAt, lastAt) + weight * Fade.factor(at, lastAt) to lastAt
    }

    private fun Usage.withHour(bucket: Int, value: Double) = when (bucket) {
        0 -> copy(h0 = value)
        1 -> copy(h1 = value)
        2 -> copy(h2 = value)
        else -> copy(h3 = value)
    }

    private fun merge(a: Usage, b: Usage): Usage {
        val at = maxOf(a.lastAt, b.lastAt)
        val fa = Fade.factor(a.lastAt, at)
        val fb = Fade.factor(b.lastAt, at)
        return Usage(a.itemId, a.opens * fa + b.opens * fb, a.h0 * fa + b.h0 * fb, a.h1 * fa + b.h1 * fb,
            a.h2 * fa + b.h2 * fb, a.h3 * fa + b.h3 * fb, at)
    }

    /**
     * Rows from the counters FTW kept in its main prefs before (`open_count_<key>`
     * and `tb_<part of day>_<package>`). A key is a package for apps, already an
     * id for links and shortcuts. Scaled to at most [LEGACY_TOTAL] opens in all.
     */
    internal fun legacyRows(counters: Map<String, Int>, userId: Int, now: Long): List<Usage> {
        fun idOf(key: String) = if (key.startsWith("link:") || key.startsWith("shortcut:")) key else UsageIds.app(key, userId)
        val opens = HashMap<String, Double>()
        val hours = HashMap<String, DoubleArray>()
        for ((key, count) in counters) {
            if (count <= 0) continue
            when {
                key.startsWith(Prefs.OPEN_COUNT_PREFIX) ->
                    opens.merge(idOf(key.removePrefix(Prefs.OPEN_COUNT_PREFIX)), count.toDouble(), Double::plus)
                key.startsWith(Prefs.TIME_BUCKET_PREFIX) -> {
                    val rest = key.removePrefix(Prefs.TIME_BUCKET_PREFIX)
                    val bucket = rest.substringBefore('_').toIntOrNull()?.takeIf { it in 0..3 } ?: continue
                    hours.getOrPut(idOf(rest.substringAfter('_'))) { DoubleArray(4) }[bucket] += count.toDouble()
                }
            }
        }
        val total = opens.values.sum()
        if (total <= 0.0) return emptyList()
        val scale = minOf(1.0, LEGACY_TOTAL / total)
        return opens.map { (id, count) ->
            val h = hours[id] ?: DoubleArray(4)
            Usage(id, count * scale, h[0] * scale, h[1] * scale, h[2] * scale, h[3] * scale, now)
        }
    }
}

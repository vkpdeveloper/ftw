package com.vkpdeveloper.ftw.helper

import android.content.Context
import androidx.core.content.edit
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ranker.AppAliasEntity
import com.vkpdeveloper.ftw.ranker.RankerDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

/**
 * Single funnel for per-app search aliases. An alias is a user-chosen string
 * that opens an app even though it isn't part of the app's real label
 * (e.g. typing `bus` to open WhatsApp Business, or `tg` to promote one Telegram
 * client over its clones).
 *
 * Matching is **contains-based**: an alias matches when the typed query is a
 * substring of the (compacted) alias — see [com.vkpdeveloper.ftw.helper.AppIndex.matchScore].
 *
 * Storage is three-tiered, all kept in sync through this object:
 *   - in-memory map → read synchronously by [AppIndex] while building the index,
 *   - [Prefs.appAliasesJson] → live store that triggers the `config.json` mirror,
 *   - Room `app_aliases` table → durable backup that survives a cleared Prefs.
 */
object AppAliasController {

    // package → list of raw (user-entered) aliases.
    private val cache = AtomicReference<Map<String, List<String>>>(emptyMap())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Flips true once the cache reflects Prefs. Guards against AppIndex
    // building its raw index before init() has run (Application.onCreate kicks
    // off the index rebuild before MainActivity.onCreate calls init()) — that
    // race used to bake empty alias lists into the index for the whole session.
    @Volatile
    private var loaded = false

    @Volatile
    private var roomChecked = false

    private const val PREFS_FILE = "com.vkpdeveloper.ftw"
    private const val ROOM_CHECKED = "APP_ALIASES_ROOM_CHECKED"

    private const val MAX_ALIASES_PER_APP = 8
    private const val MAX_ALIAS_LENGTH = 30

    /** Raw aliases for an app (for display/editing). */
    fun aliasesFor(packageName: String): List<String> = cache.get()[packageName].orEmpty()

    /** Whole map snapshot (for the config mirror). */
    fun all(): Map<String, List<String>> = cache.get()

    /**
     * Seed the in-memory cache. Prefs is authoritative when present; otherwise
     * hydrate from the Room table (e.g. after Prefs was cleared) and write it
     * back into Prefs so the rest of the app sees it synchronously.
     */
    fun init(context: Context, prefs: Prefs) {
        loadFromPrefs(context, prefs)
    }

    /**
     * Make sure the cache reflects Prefs before anyone reads it. Called by
     * [AppIndex] at the top of every raw-index rebuild so the index can never
     * be built from a not-yet-initialized (empty) cache, regardless of which
     * entry point (Application vs MainActivity) won the startup race.
     */
    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            loadFromPrefs(context.applicationContext, Prefs(context.applicationContext))
        }
    }

    private fun loadFromPrefs(context: Context, prefs: Prefs) {
        cache.set(parse(prefs.appAliasesJson))
        loaded = true
        if (cache.get().isNotEmpty()) return
        // Room only matters when Prefs lost its aliases. The flag lives in the
        // same prefs file, so a cleared file brings the check back; otherwise
        // an install without aliases skips opening the database on every start.
        val state = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        if (roomChecked || state.getBoolean(ROOM_CHECKED, false)) return
        roomChecked = true
        scope.launch {
            val fromRoom = withContext(Dispatchers.IO) {
                RankerDatabase.getInstance(context).appAliasDao().getAll()
                    .groupBy({ it.packageName }, { it.alias })
            }
            if (fromRoom.isNotEmpty() && parse(prefs.appAliasesJson).isEmpty()) {
                cache.set(fromRoom)
                prefs.appAliasesJson = serialize(fromRoom)
                AppIndex.onAliasesChanged(context)
            }
            state.edit { putBoolean(ROOM_CHECKED, true) }
        }
    }

    /**
     * Replace the alias list for [packageName]. Blank/duplicate entries are
     * dropped. Updates memory + Prefs synchronously and mirrors to Room in the
     * background, then triggers a drawer re-index.
     */
    fun setAliases(context: Context, prefs: Prefs, packageName: String, aliases: List<String>) {
        val cleaned = aliases
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .map { it.take(MAX_ALIAS_LENGTH) }
            .distinctBy { it.lowercase() }
            .take(MAX_ALIASES_PER_APP)

        // If the cache never got seeded this session, seed it from Prefs first
        // so a save for one app doesn't wipe every other app's aliases.
        ensureLoaded(context)

        val next = cache.get().toMutableMap()
        if (cleaned.isEmpty()) next.remove(packageName) else next[packageName] = cleaned
        cache.set(next)
        prefs.appAliasesJson = serialize(next)

        scope.launch {
            val dao = RankerDatabase.getInstance(context).appAliasDao()
            dao.deleteForPackage(packageName)
            if (cleaned.isNotEmpty()) {
                dao.insertAll(cleaned.map { AppAliasEntity(packageName, it) })
            }
        }
        AppIndex.onAliasesChanged(context)
    }

    /** Apply a full map from `config.json` to memory + Prefs + Room. */
    fun applyFromConfig(context: Context, prefs: Prefs, map: Map<String, List<String>>) {
        val cleaned = map.mapValues { (_, v) ->
            v.map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
        }.filterValues { it.isNotEmpty() }
        cache.set(cleaned)
        loaded = true
        prefs.appAliasesJson = serialize(cleaned)
        scope.launch {
            val dao = RankerDatabase.getInstance(context).appAliasDao()
            cleaned.forEach { (pkg, list) ->
                dao.deleteForPackage(pkg)
                dao.insertAll(list.map { AppAliasEntity(pkg, it) })
            }
        }
    }

    fun parse(json: String): Map<String, List<String>> {
        if (json.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            val out = LinkedHashMap<String, List<String>>()
            obj.keys().forEach { pkg ->
                val arr = obj.optJSONArray(pkg) ?: return@forEach
                val list = (0 until arr.length())
                    .map { arr.optString(it) }
                    .filter { it.isNotBlank() }
                if (list.isNotEmpty()) out[pkg] = list
            }
            out
        }.getOrDefault(emptyMap())
    }

    fun serialize(map: Map<String, List<String>>): String {
        if (map.isEmpty()) return ""
        val obj = JSONObject()
        map.forEach { (pkg, list) ->
            if (list.isNotEmpty()) obj.put(pkg, JSONArray(list))
        }
        return obj.toString()
    }
}

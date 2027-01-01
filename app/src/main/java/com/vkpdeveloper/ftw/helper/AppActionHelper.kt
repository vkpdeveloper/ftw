package com.vkpdeveloper.ftw.helper

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import androidx.annotation.RequiresApi
import com.vkpdeveloper.ftw.config.SearchConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.SearchResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/**
 * Curated app deeplinks plus the device's static / dynamic / pinned
 * [LauncherApps.ShortcutQuery] shortcuts.
 *
 * Two independent sources:
 *
 *  1. **Verb-prefixed deeplinks** — "wa <contact>", "spotify <song>",
 *     "maps <place>", "yt <query>", "x <query>". These match by leading
 *     verb tokens and pass the remainder of the query as the argument.
 *
 *  2. **Static/dynamic shortcuts** — surfaced by [LauncherApps.getShortcuts]
 *     when FTW is the default launcher and the app has declared shortcuts.
 *     Matched by shortcut label. Pinned ones are left out: they are rows of
 *     their own (see [com.vkpdeveloper.ftw.shortcuts.PinnedShortcuts]).
 *
 * Both produce [SearchResult.AppAction] so they share rendering and
 * click handling downstream.
 */
object AppActionHelper {

    private data class DeeplinkSpec(
        val verbs: List<String>,
        val title: (arg: String) -> String,
        val packageName: String,
        val appLabel: String,
        val build: (arg: String) -> Intent?,
    )

    private val deeplinks: List<DeeplinkSpec> = listOf(
        DeeplinkSpec(
            verbs = listOf("wa", "whatsapp"),
            title = { arg -> "WhatsApp · $arg" },
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            build = { arg ->
                val phone = arg.filter { it.isDigit() || it == '+' }
                if (phone.length >= 7) {
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/${phone.removePrefix("+")}"))
                } else {
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/?text=" + Uri.encode(arg)))
                }
            }
        ),
        DeeplinkSpec(
            verbs = listOf("spotify", "spot"),
            title = { arg -> "Spotify · search $arg" },
            packageName = "com.spotify.music",
            appLabel = "Spotify",
            build = { arg ->
                Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${Uri.encode(arg)}"))
            }
        ),
        DeeplinkSpec(
            verbs = listOf("maps", "gmap", "gmaps", "map"),
            title = { arg -> "Maps · $arg" },
            packageName = "com.google.android.apps.maps",
            appLabel = "Google Maps",
            build = { arg ->
                Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(arg)}"))
            }
        ),
        DeeplinkSpec(
            verbs = listOf("yt", "youtube"),
            title = { arg -> "YouTube · $arg" },
            packageName = "com.google.android.youtube",
            appLabel = "YouTube",
            build = { arg ->
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(arg)))
            }
        ),
        DeeplinkSpec(
            verbs = listOf("ytm", "ytmusic", "ymusic", "music"),
            title = { arg -> "YouTube Music · $arg" },
            packageName = "com.google.android.apps.youtube.music",
            appLabel = "YouTube Music",
            build = { arg ->
                Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/search?q=" + Uri.encode(arg)))
            }
        ),
        DeeplinkSpec(
            verbs = listOf("x", "twitter"),
            title = { arg -> "X · search $arg" },
            packageName = "com.twitter.android",
            appLabel = "X",
            build = { arg ->
                Intent(Intent.ACTION_VIEW, Uri.parse("twitter://search?query=" + Uri.encode(arg)))
            }
        ),
        DeeplinkSpec(
            verbs = listOf("g", "google"),
            title = { arg -> "Google · $arg" },
            packageName = "com.google.android.googlequicksearchbox",
            appLabel = "Google",
            build = { arg ->
                Intent(Intent.ACTION_WEB_SEARCH).apply {
                    putExtra(android.app.SearchManager.QUERY, arg)
                }
            }
        ),
        DeeplinkSpec(
            verbs = listOf("call", "dial"),
            title = { arg -> "Dial · $arg" },
            packageName = "",
            appLabel = "Phone",
            build = { arg ->
                val phone = arg.filter { it.isDigit() || it == '+' || it == '#' || it == '*' }
                if (phone.isNotBlank()) {
                    Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone"))
                } else null
            }
        ),
        DeeplinkSpec(
            verbs = listOf("sms", "text"),
            title = { arg -> "SMS · $arg" },
            packageName = "",
            appLabel = "Messages",
            build = { arg ->
                val phone = arg.filter { it.isDigit() || it == '+' }
                if (phone.length >= 7) Intent(Intent.ACTION_VIEW, Uri.parse("sms:$phone")) else null
            }
        ),
    )

    /**
     * Search both deeplinks and on-device shortcuts. Caller passes the apps
     * we have indexed so we can hide deeplinks for un-installed apps.
     */
    suspend fun search(
        context: Context,
        query: String,
        installedPackages: Set<String>,
    ): List<SearchResult.AppAction> = searchScored(context, query, installedPackages).map { it.first }

    /**
     * [search] with the score drawer search ranks each by: a deeplink's verb
     * was typed on purpose ("yt lofi"), so it ranks with a word start; a
     * shortcut by its short or long label.
     */
    suspend fun searchScored(
        context: Context,
        query: String,
        installedPackages: Set<String>,
    ): List<Pair<SearchResult.AppAction, Int>> {
        if (query.isBlank()) return emptyList()
        val q = query.trim()
        val results = mutableListOf<Pair<SearchResult.AppAction, Int>>()

        // Deeplinks: leading verb match.
        val firstSpace = q.indexOf(' ')
        if (firstSpace > 0) {
            val verb = q.substring(0, firstSpace).lowercase()
            val arg = q.substring(firstSpace + 1).trim()
            for (spec in deeplinks) {
                if (verb !in spec.verbs) continue
                if (spec.packageName.isNotBlank() && spec.packageName !in installedPackages) continue
                val intent = spec.build(arg) ?: continue
                if (spec.packageName.isNotBlank()) intent.setPackage(spec.packageName)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                results.add(
                    SearchResult.AppAction(
                        title = spec.title(arg),
                        subtitle = spec.appLabel,
                        packageName = spec.packageName,
                        intent = intent,
                        source = SearchResult.AppAction.Source.DEEPLINK,
                    ) to DEEPLINK_SCORE
                )
            }
        }

        // App Shortcuts (static/dynamic) — only if FTW is the default
        // launcher. Otherwise the API throws SecurityException.
        results.addAll(searchShortcuts(context, q))

        return results
    }

    private val excludedShortcutPackages = setOf(
        "com.google.android.dialer",
        "com.android.dialer",
        "com.android.phone",
        "com.samsung.android.dialer",
        "com.google.android.apps.messaging",
        "com.android.mms",
        "com.samsung.android.messaging",
        "com.android.messaging",
    )

    fun isShortcutPackageSupported(packageName: String): Boolean = packageName !in excludedShortcutPackages

    /** A system shortcut with its labels normalized once per load, not per keystroke. */
    internal class CachedShortcut(
        val pkg: String,
        val id: String,
        val title: String,
        val labels: List<SearchMatcher.Prepared>,
        val promotional: Boolean,
    )

    private class ShortcutCache(val version: Int, val shortcuts: List<CachedShortcut>)

    // Kept from one drawer open to the next. A change moves the version on, so a
    // list that was being read while it happened is never taken for a current one.
    @Volatile private var defaultLauncher: Boolean? = null
    @Volatile private var languages: LocaleList? = null
    @Volatile private var shortcutCache: ShortcutCache? = null
    private val shortcutVersion = AtomicInteger()
    private val shortcutLoad = Mutex()
    private val appLabels = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var watching = false

    /** Run on IO when the drawer opens: becoming home doesn't notify FTW, so check it here. */
    suspend fun prewarm(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return
        val app = context.applicationContext
        val isDefault = isDefaultLauncherSafe(app)
        val current = app.resources.configuration.locales
        // Android reports shortcut changes only to the home app, and a new language renames everything.
        if ((defaultLauncher ?: isDefault) != isDefault || (languages ?: current) != current) {
            shortcutVersion.incrementAndGet()
            appLabels.clear()
        }
        defaultLauncher = isDefault
        languages = current
        if (isDefault && Prefs(app).drawerShortcutsEnabled) loadShortcuts(app)
    }

    @RequiresApi(Build.VERSION_CODES.N_MR1)
    private fun watchShortcutChanges(context: Context) {
        if (watching) return
        synchronized(this) {
            if (watching) return
            val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps ?: return
            launcher.registerCallback(object : LauncherApps.Callback() {
                private fun packagesChanged(vararg packageNames: String) {
                    shortcutVersion.incrementAndGet()
                    packageNames.forEach { appLabels.remove(it) }
                }
                override fun onShortcutsChanged(packageName: String, shortcuts: MutableList<ShortcutInfo>, user: UserHandle) {
                    shortcutVersion.incrementAndGet()
                }
                override fun onPackageRemoved(packageName: String, user: UserHandle) = packagesChanged(packageName)
                override fun onPackageAdded(packageName: String, user: UserHandle) = packagesChanged(packageName)
                override fun onPackageChanged(packageName: String, user: UserHandle) = packagesChanged(packageName)
                override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = packagesChanged(*packageNames)
                override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = packagesChanged(*packageNames)
            }, Handler(Looper.getMainLooper()))
            watching = true
        }
    }

    /** Null when the list can't be read (FTW isn't home, or the query failed). */
    @RequiresApi(Build.VERSION_CODES.N_MR1)
    private suspend fun loadShortcuts(context: Context): List<CachedShortcut>? = shortcutLoad.withLock {
        // Before the read, so no change after it goes unheard.
        watchShortcutChanges(context.applicationContext)
        val version = shortcutVersion.get()
        shortcutCache?.takeIf { it.version == version }?.shortcuts
            ?: readShortcuts(context)?.also { shortcutCache = ShortcutCache(version, it) }
    }

    @RequiresApi(Build.VERSION_CODES.N_MR1)
    private fun readShortcuts(context: Context): List<CachedShortcut>? {
        val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps ?: return null
        val flags = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
            LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
        val shortcuts = try {
            val sq = LauncherApps.ShortcutQuery().setQueryFlags(flags)
            launcher.getShortcuts(sq, Process.myUserHandle()).orEmpty()
        } catch (e: SecurityException) {
            return null
        } catch (e: Exception) {
            e.printStackTrace()
            return null
        }
        return shortcuts
            .filter { !it.isPinned && isShortcutPackageSupported(it.`package`) }
            .mapNotNull { shortcut ->
                val labels = listOfNotNull(shortcut.shortLabel?.toString(), shortcut.longLabel?.toString())
                val title = labels.firstOrNull { it.isNotBlank() } ?: return@mapNotNull null
                CachedShortcut(
                    pkg = shortcut.`package`,
                    id = shortcut.id,
                    title = title,
                    labels = labels.map { SearchMatcher.Prepared(it) },
                    promotional = labels.any { isPromotionalShortcut(it) },
                )
            }
    }

    private const val DEEPLINK_SCORE = 90

    private suspend fun searchShortcuts(context: Context, query: String): List<Pair<SearchResult.AppAction, Int>> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return emptyList()
        val isDefault = defaultLauncher ?: isDefaultLauncherSafe(context).also { defaultLauncher = it }
        if (!isDefault) return emptyList()

        val prefs = Prefs(context)
        if (!prefs.drawerShortcutsEnabled) return emptyList()
        val shortcutScope = prefs.drawerShortcutScope
        val disabledPackages = prefs.drawerShortcutDisabledPackages
        val enabledPackages = prefs.drawerShortcutEnabledPackages

        val q = SearchMatcher.Prepared(query)
        if (q.normalized.isBlank()) return emptyList()

        val shortcuts = loadShortcuts(context) ?: return emptyList()

        val best = bestShortcuts(shortcuts, q) { pkg ->
            when (shortcutScope) {
                SearchConfig.SHORTCUT_SCOPE_SELECTED -> pkg in enabledPackages
                else -> pkg !in disabledPackages
            }
        }
        return best.map { (shortcut, score) ->
            val intent = Intent(Intent.ACTION_MAIN).apply {
                setPackage(shortcut.pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // Carry shortcut metadata so the click handler can route via
                // LauncherApps.startShortcut for proper analytics.
                putExtra("ftw_shortcut_id", shortcut.id)
                putExtra("ftw_shortcut_pkg", shortcut.pkg)
            }
            SearchResult.AppAction(
                title = shortcut.title,
                subtitle = appLabel(context, shortcut.pkg),
                packageName = shortcut.pkg,
                intent = intent,
                source = SearchResult.AppAction.Source.SHORTCUT,
            ) to score
        }
    }

    /** The five best matches, best first, each with its score; equal scores keep the system's order. */
    internal fun bestShortcuts(
        shortcuts: List<CachedShortcut>,
        query: SearchMatcher.Prepared,
        packageAllowed: (String) -> Boolean,
    ): List<Pair<CachedShortcut, Int>> {
        // Dedupe by (package, shortcut id): overlapping FLAG_MATCH_* flags
        // can occasionally surface the same shortcut more than once, which
        // would later produce duplicate LazyColumn keys.
        val seen = HashSet<String>()
        return shortcuts
            .mapNotNull { shortcut ->
                if (shortcut.promotional || !packageAllowed(shortcut.pkg)) return@mapNotNull null
                val score = shortcut.labels.maxOfOrNull { SearchMatcher.matchScore(query, it) } ?: 0
                if (score == 0) null else shortcut to score
            }
            .filter { (shortcut, _) -> seen.add("${shortcut.pkg}|${shortcut.id}|${shortcut.title}") }
            .sortedByDescending { (_, score) -> score }
            .take(5)
    }

    /**
     * The application's own name. AppIndex's systemLabel is the launcher icon's
     * name, which an app can set apart from it.
     */
    private fun appLabel(context: Context, pkg: String): String = appLabels.computeIfAbsent(pkg) {
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }

    /**
     * Launches the action. For SHORTCUT actions, prefer the structured
     * LauncherApps.startShortcut path so the host app gets correct
     * shortcut analytics.
     */
    fun launch(context: Context, action: SearchResult.AppAction): Boolean {
        return try {
            if (action.source == SearchResult.AppAction.Source.SHORTCUT &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1
            ) {
                val pkg = action.intent.getStringExtra("ftw_shortcut_pkg")
                val id = action.intent.getStringExtra("ftw_shortcut_id")
                if (!pkg.isNullOrBlank() && !id.isNullOrBlank() && isDefaultLauncherSafe(context)) {
                    return startShortcut(context, pkg, id, Process.myUserHandle())
                }
            }
            context.startActivity(action.intent.also { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /**
     * Starts an app shortcut the way a launcher must. Only works while FTW is
     * the default launcher; false when the shortcut is gone or disabled.
     */
    fun startShortcut(context: Context, pkg: String, id: String, user: UserHandle): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return false
        val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps ?: return false
        return try {
            launcher.startShortcut(pkg, id, null, null, user)
            true
        } catch (e: Exception) {
            // ActivityNotFoundException, or IllegalStateException for a locked profile.
            e.printStackTrace()
            false
        }
    }

    private val promotionalKeywords = listOf(
        "rate us", "rate app", "share app", "invite friend", "refer",
        "upgrade", "premium", "subscribe", "buy", "offer", "deal",
        "what's new", "whats new", "update now", "get pro", "go pro",
        "feedback", "review", "tell a friend",
    )

    private fun isPromotionalShortcut(label: String): Boolean {
        val l = label.lowercase()
        return promotionalKeywords.any { l.contains(it) }
    }

    private fun isDefaultLauncherSafe(context: Context): Boolean = try {
        context.isDefaultLauncher()
    } catch (e: Exception) {
        false
    }
}

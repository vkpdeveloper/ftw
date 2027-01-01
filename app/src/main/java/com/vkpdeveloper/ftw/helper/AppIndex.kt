package com.vkpdeveloper.ftw.helper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.Collator
import java.text.CollationKey
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

data class IndexedApp(
    val model: AppModel,
    val label: SearchMatcher.Prepared,
    /** User-defined search aliases, stored compacted (lowercased, no separators). */
    val aliasesCompact: List<String> = emptyList(),
    /** The app's own name when it was renamed, so the name it came with still finds it. */
    val originalLabel: SearchMatcher.Prepared? = null,
    /** The name Android gives the app, before any rename. */
    val systemLabel: String = model.appLabel,
) {
    val normalizedLabel: String get() = label.normalized
    val compactLabel: String get() = label.compact
    val acronym: String get() = label.acronym
}

private data class DerivedAppsKey(
    val renamesVersion: Long,
    val rawVersion: Long,
)

object AppIndex {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rawApps = AtomicReference<List<IndexedApp>>(emptyList())
    private val rawAppsByKey = AtomicReference<Map<String, IndexedApp>>(emptyMap())
    private val derivedCache = AtomicReference<Map<DerivedAppsKey, List<AppModel>>>(emptyMap())
    private val rawVersion = AtomicReference(0L)
    private val renameVersion = AtomicReference(0L)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** One build at a time; cold-start callers wait for it instead of each building their own. */
    private val buildLock = Mutex()
    private val pendingRefresh = AtomicReference<Job?>(null)

    /** Packages that changed since the last refresh. A null among them means every app. */
    private val changedPackages = AtomicReference<Set<String?>>(emptySet())
    private val swapLock = Any()

    @Volatile
    private var built = false

    /** The profiles and languages of the last full build. Once either differs, every app has to be read again. */
    private var builtFor: Pair<List<UserHandle>, LocaleList>? = null

    @Volatile
    private var packageReceiverRegistered = false

    @Volatile
    private var prefsListenerRegistered = false

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val appContext = context?.applicationContext ?: return
            scheduleRefresh(appContext, intent?.data?.schemeSpecificPart)
        }
    }

    /** Package broadcasts only cover the phone's own user, so a work profile's changes come from here. */
    private class OtherProfiles(private val context: Context) : LauncherApps.Callback() {
        private fun changed(user: UserHandle, vararg packageNames: String) {
            if (user == Process.myUserHandle()) return
            packageNames.forEach { scheduleRefresh(context, it) }
        }

        override fun onPackageRemoved(packageName: String, user: UserHandle) = changed(user, packageName)
        override fun onPackageAdded(packageName: String, user: UserHandle) = changed(user, packageName)
        override fun onPackageChanged(packageName: String, user: UserHandle) = changed(user, packageName)
        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) =
            changed(user, *packageNames)
        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) =
            changed(user, *packageNames)
    }

    private var prefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun start(context: Context) {
        val appContext = context.applicationContext
        registerPackageReceiver(appContext)
        registerPrefsListener(appContext)
        warmUp(appContext)
    }

    fun warmUp(context: Context) {
        val appContext = context.applicationContext
        scope.launch { buildLock.withLock { rebuildRawIndex(appContext) } }
    }

    /**
     * Package broadcasts arrive in bursts (a Play update sends several per
     * app, a batch of updates dozens), so they share one refresh. The old
     * index stays readable until the new one replaces it.
     */
    private fun scheduleRefresh(context: Context, packageName: String?) {
        changedPackages.updateAndGet { it + packageName }
        val job = scope.launch {
            delay(PACKAGE_REFRESH_DEBOUNCE_MS)
            buildLock.withLock {
                // Taken under the lock: a job cancelled while it waits leaves its packages to the next one.
                val packages = changedPackages.getAndSet(emptySet())
                val refreshed = runCatching { refreshPackages(context, packages) }.getOrDefault(false)
                if (!refreshed) rebuildRawIndex(context)
            }
        }
        pendingRefresh.getAndSet(job)?.cancel()
    }

    private const val PACKAGE_REFRESH_DEBOUNCE_MS = 800L

    suspend fun apps(context: Context): MutableList<AppModel> {
        val appContext = context.applicationContext
        if (!built) {
            buildLock.withLock { if (!built) rebuildRawIndex(appContext) }
        }
        // A rename since the index was built: relabel in place, so the new
        // name shows and finds the app now, not after the next install.
        if (labelsVersion != renameVersion.get()) {
            buildLock.withLock { if (labelsVersion != renameVersion.get()) relabel(appContext) }
        }
        val key = DerivedAppsKey(
            renamesVersion = renameVersion.get(),
            rawVersion = rawVersion.get(),
        )
        derivedCache.get()[key]?.let { return it.toMutableList() }

        val models = rawApps.get().map { it.model }

        derivedCache.updateAndGet { it + (key to models) }
        return models.toMutableList()
    }

    fun snapshot(): List<IndexedApp> = rawApps.get()

    fun invalidateDerived() {
        derivedCache.set(emptyMap())
        listeners.forEach { runCatching { it.invoke() } }
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun registerPackageReceiver(context: Context) {
        if (packageReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        // On its own: a filter with a data scheme never matches a broadcast without data.
        val localeFilter = IntentFilter(Intent.ACTION_LOCALE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(packageReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            context.registerReceiver(packageReceiver, localeFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(packageReceiver, filter)
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(packageReceiver, localeFilter)
        }
        runCatching {
            val launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
            launcherApps.registerCallback(OtherProfiles(context), Handler(Looper.getMainLooper()))
        }
        packageReceiverRegistered = true
    }

    private fun registerPrefsListener(context: Context) {
        if (prefsListenerRegistered) return
        val sharedPreferences = context.getSharedPreferences("com.vkpdeveloper.ftw", 0)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null) return@OnSharedPreferenceChangeListener
            if (key.contains('.') && !Prefs.isUsageCounterKey(key)) {
                renameVersion.updateAndGet { it + 1L }
                invalidateDerived()
            }
        }
        sharedPreferences.registerOnSharedPreferenceChangeListener(listener)
        prefsListener = listener
        prefsListenerRegistered = true
    }

    /** The rename version the index's labels were last read at. */
    @Volatile
    private var labelsVersion = -1L

    private fun relabel(context: Context) {
        labelsVersion = renameVersion.get()
        val renames = renameLookup(context)
        synchronized(swapLock) {
            publish(rawApps.get().map { app -> withLabel(app, renames(app.model.appPackage).ifBlank { app.systemLabel }) })
        }
        rawVersion.updateAndGet { it + 1L }
        derivedCache.set(emptyMap())
    }

    /** [app] under [label], keeping the name it came with findable when that differs. */
    internal fun withLabel(app: IndexedApp, label: String): IndexedApp {
        if (label == app.model.appLabel) return app
        return app.copy(
            model = app.model.copy(appLabel = label),
            label = SearchMatcher.Prepared(label),
            originalLabel = if (label != app.systemLabel) SearchMatcher.Prepared(app.systemLabel) else null,
        )
    }

    private suspend fun rebuildRawIndex(context: Context) {
        labelsVersion = renameVersion.get()
        // Aliases must be in memory before we bake them into IndexedApps —
        // Application.onCreate can trigger this rebuild before MainActivity
        // has called AppAliasController.init().
        AppAliasController.ensureLoaded(context)
        val buildingFor = profilesAndLanguages(context)
        val languages = buildingFor.second.toLanguageTags()
        val nameFile = AppNameFile(File(context.noBackupFilesDir, "app_names.json"))
        val savedNames = nameFile.read(languages)
        // Only the first build goes by them: a later one runs because something changed.
        val knownNames = savedNames.takeUnless { built }.orEmpty()
        val names = HashMap<AppNameFile.Key, String>()
        val indexed = PerfLog.measure("apps.index.build") {
            readApps(context, buildingFor.first, listOf(null)) { savedNameOrRead(it, knownNames, names) }
        }
        // Aliases are read inside the swap so an alias edited mid-build is never lost.
        // How each name sounds, worked out here off the main thread, not on the first keystroke that needs it.
        indexed.forEach { it.label.skeletons }
        synchronized(swapLock) {
            publish(indexed.map { it.copy(aliasesCompact = compactAliasesFor(it.model.appPackage)) })
        }
        builtFor = buildingFor
        built = true
        rawVersion.updateAndGet { it + 1L }
        derivedCache.set(emptyMap())
        listeners.forEach { runCatching { it.invoke() } }
        // If the language changed during the build, some names may already be in the new one.
        if (names != savedNames && LocaleList.getDefault() == buildingFor.second) {
            scope.launch { buildLock.withLock { nameFile.write(languages, names) } }
        }
    }

    private fun savedNameOrRead(
        app: LauncherActivityInfo,
        known: Map<AppNameFile.Key, String>,
        names: MutableMap<AppNameFile.Key, String>,
    ): String {
        // A name given as plain text costs nothing to read, and the system can swap it without an update (a SIM's menu).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && app.activityInfo.nonLocalizedLabel != null) return app.label.toString()
        val source = app.applicationInfo.sourceDir ?: return app.label.toString()
        val key = AppNameFile.Key(app.componentName.packageName, app.componentName.className, source, File(source).lastModified())
        return AppNameFile.nameOf(key, known, names) { app.label.toString() }
    }

    /** Reads only [packages] again. False when that can't give what a full build would. */
    private fun refreshPackages(context: Context, packages: Set<String?>): Boolean {
        val now = profilesAndLanguages(context)
        if (null in packages || builtFor != now) return false
        val names = packages.filterNotNull().toSet()
        val fresh = PerfLog.measure("apps.index.refresh") { readApps(context, now.first, names) { it.label.toString() } }
        fresh.forEach { it.label.skeletons }
        synchronized(swapLock) {
            val current = rawApps.get()
            val withAliases = fresh.map { it.copy(aliasesCompact = compactAliasesFor(it.model.appPackage)) }
            val merged = merge(current, names, withAliases) ?: return false
            if (merged === current) return true
            publish(merged)
        }
        rawVersion.updateAndGet { it + 1L }
        invalidateDerived()
        return true
    }

    private fun profilesAndLanguages(context: Context): Pair<List<UserHandle>, LocaleList> {
        val userManager = context.getSystemService(Context.USER_SERVICE) as UserManager
        return userManager.userProfiles to LocaleList.getDefault()
    }

    /** The launcher apps of [packageNames], where null stands for every package. [nameOf] gives Android's name for one. */
    private fun readApps(
        context: Context,
        profiles: List<UserHandle>,
        packageNames: Collection<String?>,
        nameOf: (LauncherActivityInfo) -> String,
    ): List<IndexedApp> {
        val launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        val collator = Collator.getInstance()
        val renames = renameLookup(context)
        val allApps = mutableListOf<AppModel>()
        val systemLabels = java.util.IdentityHashMap<AppModel, String>()
        for (profile in profiles) {
            for (app in packageNames.flatMap { launcherApps.getActivityList(it, profile) }) {
                if (app.applicationInfo.packageName == BuildConfig.APPLICATION_ID) continue
                val systemLabel = nameOf(app)
                val baseLabel = renames(app.applicationInfo.packageName).ifBlank { systemLabel }
                val model = AppModel(
                    appLabel = baseLabel,
                    key = collator.getCollationKey(systemLabel),
                    appPackage = app.applicationInfo.packageName,
                    activityClassName = app.componentName.className,
                    user = profile,
                )
                allApps += model
                if (baseLabel != systemLabel) systemLabels[model] = systemLabel
            }
        }
        return inDrawerOrder(allApps, systemLabels)
    }

    /** [systemLabels] holds the renamed apps only. */
    internal fun inDrawerOrder(apps: List<AppModel>, systemLabels: Map<AppModel, String>): List<IndexedApp> =
        dedupeSettingsActivities(apps)
            .sorted()
            .map { model ->
                val systemLabel = systemLabels[model]
                IndexedApp(
                    model = model,
                    label = SearchMatcher.Prepared(model.appLabel),
                    originalLabel = systemLabel?.let { SearchMatcher.Prepared(it) },
                    systemLabel = systemLabel ?: model.appLabel,
                )
            }

    /**
     * [current] with the apps of [packages] replaced by [fresh], as a full
     * build would list them. [current] itself when none of them changed, null
     * when only a full build can tell the order.
     */
    internal fun merge(current: List<IndexedApp>, packages: Set<String>, fresh: List<IndexedApp>): List<IndexedApp>? {
        val before = current.filter { it.model.appPackage in packages }.groupBy { it.model.appPackage }
        val after = fresh.groupBy { it.model.appPackage }
        val changed = packages.filterTo(HashSet()) { !sameApps(before[it].orEmpty(), after[it].orEmpty()) }
        if (changed.isEmpty()) return current
        val merged = (current.filter { it.model.appPackage !in changed } + fresh.filter { it.model.appPackage in changed })
            .sortedBy { it.model }
        // Android picks the order of two packages with the same name, and only shows it when it lists them together.
        val orderUnknown = merged.zipWithNext().any { (a, b) ->
            a.model.appPackage != b.model.appPackage &&
                (a.model.appPackage in changed || b.model.appPackage in changed) &&
                a.model.compareTo(b.model) == 0
        }
        return merged.takeUnless { orderUnknown }
    }

    private fun sameApps(before: List<IndexedApp>, after: List<IndexedApp>): Boolean =
        before.size == after.size && before.zip(after).all { (old, new) ->
            old.model.user == new.model.user &&
                old.model.activityClassName == new.model.activityClassName &&
                old.model.appLabel == new.model.appLabel &&
                old.systemLabel == new.systemLabel
        }

    private fun publish(apps: List<IndexedApp>) {
        rawApps.set(apps)
        rawAppsByKey.set(
            apps.associateBy { indexKey(it.model.appPackage, it.model.user.toString(), it.model.activityClassName) }
        )
    }

    private fun indexKey(appPackage: String, user: String, activityClassName: String?): String =
        "$appPackage|$user|${activityClassName.orEmpty()}"

    // Never returns null: if the raw index map is momentarily empty (e.g. a package
    // broadcast triggered invalidateRaw() and the async rebuild hasn't finished, or the
    // two AtomicReferences are mid-update), derive the IndexedApp from the model's own
    // label so apps in a held appsList snapshot are never silently dropped from search.
    fun indexedAppFor(model: AppModel): IndexedApp =
        rawAppsByKey.get()[indexKey(model.appPackage, model.user.toString(), model.activityClassName)]
            ?: IndexedApp(
                model = model,
                label = SearchMatcher.Prepared(model.appLabel),
                aliasesCompact = compactAliasesFor(model.appPackage),
            )

    /** Whole index keyed for [indexedAppFor]-style lookups; one map read per filter pass instead of per app. */
    fun indexByKey(): Map<String, IndexedApp> = rawAppsByKey.get()

    fun keyOf(model: AppModel): String = indexKey(model.appPackage, model.user.toString(), model.activityClassName)

    fun matchScore(indexedApp: IndexedApp, query: String): Int = matchScore(indexedApp, SearchMatcher.Prepared(query))

    /**
     * The one score search both filters and ranks an app by: the label's
     * tiers (word starts included, so "ma" finds Google Maps at 90) or the
     * alias's, whichever is higher.
     */
    fun matchScore(indexedApp: IndexedApp, query: SearchMatcher.Prepared): Int {
        val compactQuery = query.compact
        // Only emoji or symbols ("🎵"): the name may hold them as typed; aliases can't.
        if (compactQuery.isBlank()) return SearchMatcher.nameScore(query, indexedApp.label)
        val alias = when {
            // Exact alias match ranks with an exact label match so an alias can
            // promote one app over same-named clones (e.g. Telegram variants).
            indexedApp.aliasesCompact.any { it == compactQuery } -> 100
            // The query is part of an alias ("bus" in "business"): above a
            // label's acronym or contains match.
            indexedApp.aliasesCompact.any { it.contains(compactQuery) } -> 90
            else -> 0
        }
        // Renamed: the app's own name still finds it, a tier under the name you gave it.
        val original = indexedApp.originalLabel?.let { minOf(SearchMatcher.nameScore(query, it), ORIGINAL_NAME_MAX) } ?: 0
        return maxOf(SearchMatcher.nameScore(query, indexedApp.label), alias, original)
    }

    private const val ORIGINAL_NAME_MAX = 90

    private fun compactAliasesFor(packageName: String): List<String> =
        AppAliasController.aliasesFor(packageName)
            .map { SearchMatcher.compact(it) }
            .filter { it.isNotBlank() }

    /**
     * Aliases only touch [IndexedApp.aliasesCompact], so refresh them in place:
     * no package query, and search never sees an empty index meanwhile.
     */
    fun onAliasesChanged(@Suppress("UNUSED_PARAMETER") context: Context) {
        synchronized(swapLock) {
            publish(rawApps.get().map { it.copy(aliasesCompact = compactAliasesFor(it.model.appPackage)) })
        }
    }

    /**
     * Rename labels live under the package name as key. Looked up per package
     * rather than copying every pref (thousands of usage counters) per build.
     */
    private fun renameLookup(context: Context): (String) -> String {
        val sp = context.applicationContext.getSharedPreferences("com.vkpdeveloper.ftw", 0)
        val seen = HashMap<String, String>()
        return { pkg ->
            seen.getOrPut(pkg) {
                // A non-string value under a package-named key is not a rename.
                runCatching { sp.getString(pkg, null) }.getOrNull().orEmpty()
            }
        }
    }

    private fun dedupeSettingsActivities(apps: List<AppModel>): List<AppModel> {
        val groupedSettingsPackages = apps
            .filter(::shouldCollapseSettingsPackage)
            .groupBy { "${it.user}|${it.appPackage}" }

        if (groupedSettingsPackages.isEmpty()) return apps

        val dedupedApps = mutableListOf<AppModel>()
        val consumedKeys = mutableSetOf<String>()
        apps.forEach { app ->
            val collapseKey = "${app.user}|${app.appPackage}"
            val settingsGroup = groupedSettingsPackages[collapseKey]
            if (settingsGroup == null) {
                dedupedApps.add(app)
                return@forEach
            }
            if (consumedKeys.add(collapseKey)) {
                dedupedApps.add(selectPrimarySettingsEntry(settingsGroup))
            }
        }
        return dedupedApps
    }

    private fun shouldCollapseSettingsPackage(app: AppModel): Boolean {
        if (!app.appPackage.startsWith("com.android")) return false
        if (!app.appPackage.contains("settings")) return false
        val className = app.activityClassName?.lowercase().orEmpty()
        return className.contains("settings")
    }

    private fun selectPrimarySettingsEntry(entries: List<AppModel>): AppModel {
        return entries.maxByOrNull(::settingsEntryPriority) ?: entries.first()
    }

    private fun settingsEntryPriority(app: AppModel): Int {
        val normalizedLabel = SearchMatcher.normalize(app.appLabel)
        val className = app.activityClassName?.lowercase().orEmpty()

        var score = 0
        if (normalizedLabel == "settings" || normalizedLabel == "system settings") score += 100
        if (normalizedLabel.startsWith("settings")) score += 60
        if (className.contains("toplevel")) score += 40
        if (className.contains("homepage")) score += 30
        if (className.contains("dashboard")) score += 20
        if (className.contains("settingshomepage")) score += 10
        score -= normalizedLabel.length
        return score
    }
}

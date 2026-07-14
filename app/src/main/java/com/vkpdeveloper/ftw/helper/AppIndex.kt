package com.vkpdeveloper.ftw.helper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.LauncherApps
import android.os.Build
import android.os.UserHandle
import android.os.UserManager
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.text.Collator
import java.text.CollationKey
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

data class IndexedApp(
    val model: AppModel,
    val normalizedLabel: String,
    val compactLabel: String,
    val acronym: String,
    /** User-defined search aliases, stored compacted (lowercased, no separators). */
    val aliasesCompact: List<String> = emptyList(),
)

private data class DerivedAppsKey(
    val includeRegularApps: Boolean,
    val includeHiddenApps: Boolean,
    val hiddenApps: Set<String>,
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

    @Volatile
    private var packageReceiverRegistered = false

    @Volatile
    private var prefsListenerRegistered = false

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val appContext = context?.applicationContext ?: return
            invalidateRaw(appContext)
            warmUp(appContext)
        }
    }

    private var prefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun start(context: Context) {
        val appContext = context.applicationContext
        registerPackageReceiver(appContext)
        registerPrefsListener(appContext)
        warmUp(appContext)
    }

    fun warmUp(context: Context) {
        scope.launch { rebuildRawIndex(context.applicationContext) }
    }

    suspend fun apps(
        context: Context,
        prefs: Prefs,
        includeRegularApps: Boolean,
        includeHiddenApps: Boolean,
    ): MutableList<AppModel> {
        val appContext = context.applicationContext
        if (rawApps.get().isEmpty()) {
            rebuildRawIndex(appContext)
        }
        if (!prefs.hiddenAppsUpdated) {
            upgradeHiddenApps(prefs)
        }
        val hiddenApps = prefs.hiddenApps.toSet()
        val key = DerivedAppsKey(
            includeRegularApps = includeRegularApps,
            includeHiddenApps = includeHiddenApps,
            hiddenApps = hiddenApps,
            renamesVersion = renameVersion.get(),
            rawVersion = rawVersion.get(),
        )
        derivedCache.get()[key]?.let { return it.toMutableList() }

        val models = rawApps.get().asSequence()
            .filter { indexed ->
                val hidden = hiddenApps.contains(indexed.model.appPackage + "|" + indexed.model.user.toString())
                when {
                    hidden && includeHiddenApps -> true
                    !hidden && includeRegularApps -> true
                    else -> false
                }
            }
            .map { it.model }
            .toList()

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

    private fun invalidateRaw(context: Context) {
        rawApps.set(emptyList())
        rawAppsByKey.set(emptyMap())
        rawVersion.updateAndGet { it + 1L }
        invalidateDerived()
        PerfLog.log("apps.invalidate.raw", rawVersion.get())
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(packageReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(packageReceiver, filter)
        }
        packageReceiverRegistered = true
    }

    private fun registerPrefsListener(context: Context) {
        if (prefsListenerRegistered) return
        val sharedPreferences = context.getSharedPreferences("com.vkpdeveloper.ftw", 0)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null) return@OnSharedPreferenceChangeListener
            if (key == "HIDDEN_APPS" || key == "HIDDEN_APPS_UPDATED" || key.contains('.')) {
                if (key.contains('.')) {
                    renameVersion.updateAndGet { it + 1L }
                }
                invalidateDerived()
            }
        }
        sharedPreferences.registerOnSharedPreferenceChangeListener(listener)
        prefsListener = listener
        prefsListenerRegistered = true
    }

    private suspend fun rebuildRawIndex(context: Context) {
        // Aliases must be in memory before we bake them into IndexedApps —
        // Application.onCreate can trigger this rebuild before MainActivity
        // has called AppAliasController.init().
        AppAliasController.ensureLoaded(context)
        val launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        val userManager = context.getSystemService(Context.USER_SERVICE) as UserManager
        val collator = Collator.getInstance()
        val renames = currentRenameMap(context)
        val built = PerfLog.measure("apps.index.build") {
            val allApps = mutableListOf<AppModel>()
            for (profile in userManager.userProfiles) {
                for (app in launcherApps.getActivityList(null, profile)) {
                    if (app.applicationInfo.packageName == BuildConfig.APPLICATION_ID) continue
                    val baseLabel = renames[app.applicationInfo.packageName].orEmpty().ifBlank { app.label.toString() }
                    allApps += AppModel(
                        appLabel = baseLabel,
                        key = collator.getCollationKey(app.label.toString()),
                        appPackage = app.applicationInfo.packageName,
                        activityClassName = app.componentName.className,
                        isNew = (System.currentTimeMillis() - app.firstInstallTime) < Constants.ONE_HOUR_IN_MILLIS,
                        user = profile,
                    )
                }
            }
            dedupeSettingsActivities(allApps)
                .sorted()
                .map { model ->
                    IndexedApp(
                        model = model,
                        normalizedLabel = SearchMatcher.normalize(model.appLabel),
                        compactLabel = SearchMatcher.compact(model.appLabel),
                        acronym = SearchMatcher.acronym(model.appLabel),
                        aliasesCompact = compactAliasesFor(model.appPackage),
                    )
                }
        }
        rawApps.set(built)
        rawAppsByKey.set(
            built.associateBy { indexKey(it.model.appPackage, it.model.user.toString(), it.model.activityClassName) }
        )
        rawVersion.updateAndGet { it + 1L }
        derivedCache.set(emptyMap())
        listeners.forEach { runCatching { it.invoke() } }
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
                normalizedLabel = SearchMatcher.normalize(model.appLabel),
                compactLabel = SearchMatcher.compact(model.appLabel),
                acronym = SearchMatcher.acronym(model.appLabel),
                aliasesCompact = compactAliasesFor(model.appPackage),
            )

    fun matchScore(indexedApp: IndexedApp, query: String): Int {
        val normalizedQuery = SearchMatcher.normalize(query)
        if (normalizedQuery.isBlank()) return 0
        val compactQuery = SearchMatcher.compact(query)
        return when {
            indexedApp.normalizedLabel == normalizedQuery || indexedApp.compactLabel == compactQuery -> 100
            // Exact alias match ranks with an exact label match so an alias can
            // promote one app over same-named clones (e.g. Telegram variants).
            indexedApp.aliasesCompact.any { it == compactQuery } -> 100
            indexedApp.normalizedLabel.startsWith(normalizedQuery) || indexedApp.compactLabel.startsWith(compactQuery) -> 95
            // Contains-based alias match: the query is a substring of an alias
            // (e.g. "bus" matches the alias "business"). Outranks label
            // acronym/contains so aliases reliably surface the intended app.
            indexedApp.aliasesCompact.any { it.contains(compactQuery) } -> 90
            indexedApp.acronym == compactQuery -> 88
            indexedApp.acronym.startsWith(compactQuery) && compactQuery.length >= 2 -> 84
            indexedApp.normalizedLabel.contains(normalizedQuery) || indexedApp.compactLabel.contains(compactQuery) -> 72
            else -> 0
        }
    }

    private fun compactAliasesFor(packageName: String): List<String> =
        AppAliasController.aliasesFor(packageName)
            .map { SearchMatcher.compact(it) }
            .filter { it.isNotBlank() }

    /** Rebuild the raw index after the alias map changes. */
    fun onAliasesChanged(context: Context) {
        invalidateRaw(context.applicationContext)
        warmUp(context.applicationContext)
    }

    private fun currentRenameMap(context: Context): Map<String, String> {
        val sp = context.applicationContext.getSharedPreferences("com.vkpdeveloper.ftw", 0)
        return sp.all.asSequence()
            .mapNotNull { (key, value) ->
                val label = value as? String ?: return@mapNotNull null
                if (!key.contains('.') || label.isBlank()) return@mapNotNull null
                key to label
            }
            .toMap()
    }

    private fun upgradeHiddenApps(prefs: Prefs) {
        val hiddenAppsSet = prefs.hiddenApps
        val newHiddenAppsSet = mutableSetOf<String>()
        for (hiddenPackage in hiddenAppsSet) {
            if (hiddenPackage.contains("|")) newHiddenAppsSet.add(hiddenPackage)
            else newHiddenAppsSet.add(hiddenPackage + android.os.Process.myUserHandle().toString())
        }
        prefs.hiddenApps = newHiddenAppsSet
        prefs.hiddenAppsUpdated = true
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

package com.vkpdeveloper.ftw.config

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.applock.AppLockGate
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.habits.HabitsConfig
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.links.LinkController
import com.vkpdeveloper.ftw.shortcuts.ShortcutKeys
import com.vkpdeveloper.ftw.storage.FtwRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/**
 * Reads and writes [AppConfig] at `<root>/finance/config.json`, where `<root>`
 * is the SAF tree the user picked as the FTW Root.
 *
 * Two flows are supported:
 *   - Pref change → debounced mirror to `config.json` (live changes from the UI
 *     are reflected on disk within ~500ms).
 *   - "Refresh config" → read `config.json` and write its contents into Prefs.
 *
 * The store treats `config.json` as the canonical user-facing source of truth.
 * Prefs is the live cache for the running app. Cache/state keys (transaction
 * hashes, exchange rates, screen-time counters, onboarding flags, …) are NOT
 * mirrored — those live in Prefs only.
 */
object AppConfigStore {

    /** [forMerchant] is null when no category was saved for the merchant. */
    data class SpendCategories(val all: List<String>, val forMerchant: String?)

    private const val TAG = "AppConfigStore"
    private const val FILE_NAME = "config.json"
    private const val DEBOUNCE_MS = 500L

    /** Keys whose changes should trigger a mirror to `config.json`. */
    private val TRACKED_KEYS = setOf(
        // home
        "HOME_APPS_NUM",
        "HOME_CONTENT",
        "HOME_ALIGNMENT",
        "HOME_BOTTOM_ALIGNMENT",
        "DATE_TIME_VISIBILITY",
        "STATUS_BAR",
        "DOCK_MODE",
        "HOME_TIME_LINE",
        "SCREEN_TIME_ENABLED",
        // appearance
        "APP_THEME",
        "TEXT_SIZE_SCALE",
        "APP_FONT",
        "APP_INK",
        "APP_STYLE",
        "GLASS_BLUR",
        "APP_CURRENCY",
        "APP_ALIASES",
        "SAVED_LINKS",
        "PROFILES",
        "AUTO_SHOW_KEYBOARD",
        "NOW_PLAYING",
        "EVENT_LINE",
        "ORDERS_LINE",
        "LIVE_LINE",
        // gestures
        "SWIPE_LEFT_ENABLED",
        "SWIPE_RIGHT_ENABLED",
        "SWIPE_DOWN_ACTION",
        "APP_PACKAGE_SWIPE_LEFT",
        "APP_PACKAGE_SWIPE_RIGHT",
        // search
        "DRAWER_SHORTCUTS_ENABLED",
        "DRAWER_SHORTCUT_SCOPE",
        "DRAWER_SHORTCUT_DISABLED_PACKAGES",
        "DRAWER_SHORTCUT_ENABLED_PACKAGES",
        Prefs.SEARCH_TYPES_OFF,
        "SEARCH_LEARNS",
        "SEARCH_SUGGESTS",
        "SEARCH_COUNTS_ALL_OPENS",
        "SEARCH_PINNED",
        "SEARCH_NEVER_SUGGEST",
        "SEARCH_ENTER_KEY",
        // AI
        "CHAT_GPT_ENABLED",
        "ASSISTANT_MODEL",
        "ASSISTANT_SPEAK_ANSWERS",
        "CHAT_GPT_MODEL",
        "CHAT_GPT_REASONING_EFFORT",
        "CHAT_GPT_BOT_NAME",
        "CHAT_GPT_PERSONA_PRESET",
        "CHAT_GPT_CUSTOM_PERSONA",
        "CHAT_GPT_USER_NAME",
        // glance bar
        "GLANCE_SHOW_BATTERY",
        "GLANCE_SHOW_SPEND",
        "GLANCE_SHOW_ALARM",
        "GLANCE_SHOW_STEPS",
        "GLANCE_SHOW_CODES",
        "GLANCE_BAR_OFFSET_X",
        "GLANCE_BAR_OFFSET_Y",
        // tips
        "TIPS_ENABLED",
        // notifications
        Prefs.HIDE_NOTIFICATIONS_DURING_DND,
        Prefs.NOTIFICATIONS_ONLY_IN_SHADE,
        // offers
        "OFFERS_FILTER_ENABLED",
        "OFFER_CORRECTIONS",
        // app lock
        Prefs.APP_LOCK_ENABLED,
        Prefs.APP_LOCK_PACKAGES,
        Prefs.AI_MODE,
        Prefs.AI_SCOPES_OFF,
        Prefs.SHARE_USAGE,
        Prefs.UPDATE_AUTO_CHECK,
        // focus
        Prefs.DEEP_MODE_BLOCKED_APPS,
        Prefs.DEEP_MODE_DEFAULT_MINUTES,
        // labs
        "WIDGETS_LAB",
        Prefs.AGENT_POINTER,
        Prefs.DEV_MODE,
        Prefs.DEV_APPS,
        Prefs.DEV_SHELL,
        Prefs.DEV_DISPLAY,
        Prefs.DEV_MULTI_DISPLAY,
        Prefs.BACKGROUND_RUNS,
        // computers
        Prefs.COMPANION_ENABLED,
        Prefs.COMPANION_NOTIFICATIONS,
        Prefs.COMPANION_NOTIFICATIONS_OFF,
        Prefs.COMPANION_CALLS,
        Prefs.COMPANION_PHOTOS,
        Prefs.COMPANION_SCREEN_TIME,
        Prefs.COMPANION_NEARBY,
        Prefs.COMPANION_CLIPBOARD,
        Prefs.COMPANION_DND_SYNC,
        Prefs.COMPANION_NOTIFY_DURING_DND,
        Prefs.COMPANION_CAMERA,
        Prefs.COMPANION_FILES,
        Prefs.COMPANION_TEXTS,
        Prefs.COMPANION_CALL_LOG,
        Prefs.AGENT_ACTIVITY,
    ) + (1..8).flatMap { i ->
        listOf("APP_NAME_$i", "APP_PACKAGE_$i", "APP_ACTIVITY_CLASS_NAME_$i", "APP_USER_$i")
    }.toSet()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pendingWrite = AtomicReference<Job?>(null)
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    @Volatile
    private var mirroringPaused = false

    /**
     * Separate from [mirroringPaused] on purpose. Several internal methods
     * (`saveHabits`, `refreshFromFile`, …) set that flag true
     * and unconditionally clear it in a `finally`; if an external pause shared
     * it, any of them running inside a paused window would un-pause early. A
     * counter keeps nesting honest, and the listener respects both.
     */
    private val externalPauseDepth = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * Snapshot Prefs into [AppConfig], creating the JSON file if missing.
     * Writes to whichever root [FtwRoot] resolves to.
     */
    suspend fun ensureExists(context: Context): Boolean = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val rootUri = FtwRoot.uriString(context)
        val rootDir = FtwRoot.dir(context) ?: return@withContext false
        migrateLegacyLocation(context, rootDir)
        // Always snapshot — if the file already exists, mergeWithExisting in
        // writeConfigFile preserves user-edited categories/merchantCategories
        // while folding in any renames or gesture targets from Prefs that
        // weren't yet recorded on disk.
        writeConfigFile(context, rootDir, snapshotFromPrefs(context, prefs), prefs, rootUri)
        true
    }

    /** Force-overwrite `config.json` with the current Prefs values. */
    suspend fun snapshotNow(context: Context): Boolean = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val rootUri = FtwRoot.uriString(context)
        val rootDir = FtwRoot.dir(context) ?: return@withContext false
        val existing = FtwRoot.child(context, rootDir, FILE_NAME)?.takeIf { it.isFile }
        if (existing != null && hasExternalChanges(prefs, rootUri, existing)) {
            return@withContext refreshFromFile(context, prefs, rootUri, rootDir, existing, cancelScheduledMirror = false) != null
        }
        writeConfigFile(context, rootDir, snapshotFromPrefs(context, prefs), prefs, rootUri, existing)
        true
    }

    suspend fun refreshIfChanged(context: Context): AppConfig? = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val rootUri = FtwRoot.uriString(context)
        val rootDir = FtwRoot.dir(context) ?: return@withContext null
        migrateLegacyLocation(context, rootDir)
        val file = FtwRoot.child(context, rootDir, FILE_NAME)?.takeIf { it.isFile } ?: return@withContext null
        if (!hasExternalChanges(prefs, rootUri, file)) {
            return@withContext null
        }
        refreshFromFile(context, prefs, rootUri, rootDir, file)
    }

    /**
     * Read `config.json` from disk and apply it to Prefs. Returns the loaded
     * config (or `null` if unavailable). Caller is responsible for any UI
     * refresh (e.g. recreating the activity to re-apply theme/text size).
     *
     * The mirror listener is paused around the apply, and any in-flight
     * debounced write is cancelled, so a refresh cannot race with itself.
     */
    suspend fun refresh(context: Context): AppConfig? = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val rootUri = FtwRoot.uriString(context)
        val rootDir = FtwRoot.dir(context) ?: return@withContext null
        migrateLegacyLocation(context, rootDir)
        val file = FtwRoot.child(context, rootDir, FILE_NAME)?.takeIf { it.isFile } ?: return@withContext null
        refreshFromFile(context, prefs, rootUri, rootDir, file)
    }

    /**
     * Read just the habits section without applying anything to Prefs.
     * Habits live solely in `config.json` — they have no Prefs counterpart.
     */
    suspend fun loadHabitsOnly(context: Context): HabitsConfig = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val rootUri = FtwRoot.uriString(context)
        val rootDir = FtwRoot.dir(context) ?: return@withContext HabitsConfig()
        val file = FtwRoot.child(context, rootDir, FILE_NAME)?.takeIf { it.isFile } ?: return@withContext HabitsConfig()
        val text = runCatching {
            context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return@withContext HabitsConfig()
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return@withContext HabitsConfig()
        HabitsConfig.fromJson(json.optJSONArray("habits"))
    }

    /**
     * Patch only the `habits` array in `config.json`. All other keys are
     * preserved verbatim. Pauses the mirror listener and any in-flight
     * debounced snapshot so neither stomps the write.
     */
    suspend fun saveHabits(context: Context, config: HabitsConfig): Boolean = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val rootUri = FtwRoot.uriString(context)
        val rootDir = FtwRoot.dir(context) ?: return@withContext false

        pendingWrite.getAndSet(null)?.let { runCatching { it.cancelAndJoin() } }
        mirroringPaused = true
        try {
            val target = FtwRoot.child(context, rootDir, FILE_NAME)?.takeIf { it.isFile }
                ?: run {
                    writeConfigFile(context, rootDir, snapshotFromPrefs(context, prefs), prefs, rootUri)
                    FtwRoot.child(context, rootDir, FILE_NAME)?.takeIf { it.isFile } ?: return@withContext false
                }
            val text = context.contentResolver.openInputStream(target.uri)
                ?.bufferedReader()?.use { it.readText() } ?: return@withContext false
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return@withContext false
            json.put("habits", config.toJson())
            context.contentResolver.openOutputStream(target.uri, "wt")?.use {
                it.write(json.toString(2).toByteArray())
            } ?: return@withContext false
            updateRefreshMarker(prefs, rootUri, target)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to save habits", t)
            false
        } finally {
            mirroringPaused = false
        }
    }

    /** Read the categories list, falling back to defaults, and the category saved for [merchant]. */
    suspend fun loadSpendCategories(context: Context, merchant: String): SpendCategories = withContext(Dispatchers.IO) {
        val defaults = SpendCategories(AppConfig.DEFAULT_CATEGORIES, null)
        val rootDir = FtwRoot.dir(context) ?: return@withContext defaults
        migrateLegacyLocation(context, rootDir)
        val file = FtwRoot.child(context, rootDir, FILE_NAME)?.takeIf { it.isFile } ?: return@withContext defaults
        val text = runCatching {
            context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return@withContext defaults
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return@withContext defaults
        spendCategories(json, merchant)
    }

    @androidx.annotation.VisibleForTesting
    internal fun spendCategories(json: JSONObject, merchant: String): SpendCategories {
        val categories = runCatching { AppConfig.fromJson(json).categories }
            .getOrDefault(AppConfig.DEFAULT_CATEGORIES)
            .ifEmpty { AppConfig.DEFAULT_CATEGORIES }
        return SpendCategories(categories, merchantCategory(json, merchant))
    }

    /** Match is case-insensitive on the normalized merchant string. */
    private fun merchantCategory(json: JSONObject, merchant: String): String? {
        val key = merchant.trim().lowercase()
        if (key.isBlank()) return null
        val map = json.optJSONObject("merchantCategories") ?: return null
        // Direct hit on normalized key first; otherwise scan keys case-insensitively.
        return map.optString(key).takeIf { it.isNotBlank() }
            ?: map.keys().asSequence().firstOrNull { it.equals(key, ignoreCase = true) }
                ?.let { map.optString(it).takeIf { v -> v.isNotBlank() } }
    }

    /**
     * Persist a merchant→category mapping into `config.json`. Patches only the
     * `merchantCategories` object; all other keys are preserved verbatim, even
     * if they aren't part of the [AppConfig] schema. No-op if the merchant
     * string is blank.
     */
    suspend fun saveMerchantCategory(
        context: Context,
        merchant: String,
        category: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val key = merchant.trim().lowercase()
        if (key.isBlank() || category.isBlank()) return@withContext false
        val prefs = Prefs(context)
        val rootUri = FtwRoot.uriString(context)
        val rootDir = FtwRoot.dir(context) ?: return@withContext false

        // Make sure any in-flight pref mirror finishes before we patch on disk,
        // and pause the listener so this write isn't immediately stomped by a
        // racing snapshot.
        pendingWrite.getAndSet(null)?.let { runCatching { it.cancelAndJoin() } }
        mirroringPaused = true
        try {
            val target = FtwRoot.child(context, rootDir, FILE_NAME)?.takeIf { it.isFile }
                ?: run {
                    // No file yet — fall back to creating one from current prefs first.
                    writeConfigFile(context, rootDir, snapshotFromPrefs(context, prefs), prefs, rootUri)
                    FtwRoot.child(context, rootDir, FILE_NAME)?.takeIf { it.isFile } ?: return@withContext false
                }

            val text = context.contentResolver.openInputStream(target.uri)
                ?.bufferedReader()
                ?.use { it.readText() }
                ?: return@withContext false
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return@withContext false
            val map = json.optJSONObject("merchantCategories") ?: JSONObject()
            map.put(key, category)
            json.put("merchantCategories", map)

            context.contentResolver.openOutputStream(target.uri, "wt")?.use {
                it.write(json.toString(2).toByteArray())
            } ?: return@withContext false
            updateRefreshMarker(prefs, rootUri, target)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to save merchant category", t)
            false
        } finally {
            mirroringPaused = false
        }
    }

    /**
     * Start mirroring tracked Pref changes to `config.json`. Idempotent and
     * process-wide (the listener holds the application context). Call from
     * `MainActivity.onCreate`; never stop it from `onDestroy`, which runs
     * after a recreated activity has already started.
     */
    fun startMirroring(context: Context) {
        if (listener != null) return
        val appContext = context.applicationContext
        val prefsFile = appContext.getSharedPreferences("com.vkpdeveloper.ftw", 0)
        val handler = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (mirroringPaused || externalPauseDepth.get() > 0) return@OnSharedPreferenceChangeListener
            if (key == null) return@OnSharedPreferenceChangeListener
            // Tracked schema key, or a rename event (rename stores label under
            // the package name as key — package names always contain a dot,
            // none of our schema keys do). Launch counters carry the package
            // name too but never reach config.json.
            if (key !in TRACKED_KEYS && (!key.contains('.') || Prefs.isUsageCounterKey(key))) return@OnSharedPreferenceChangeListener
            scheduleMirror(appContext)
        }
        listener = handler
        prefsFile.registerOnSharedPreferenceChangeListener(handler)
    }

    fun stopMirroring(context: Context) {
        val handler = listener ?: return
        val prefsFile = context.applicationContext
            .getSharedPreferences("com.vkpdeveloper.ftw", 0)
        prefsFile.unregisterOnSharedPreferenceChangeListener(handler)
        listener = null
    }

    /**
     * Mute the mirror while something else writes Prefs and `config.json`
     * together, and cancel any debounced snapshot already queued.
     *
     * Needed by the Drive restore, which writes `config.json` straight to the
     * root and then bulk-imports Prefs. Every dotted key (app rename labels)
     * passes the listener filter, so without this a restore would schedule
     * dozens of mirror writes that race the file it just wrote. [stopMirroring]
     * is not enough on its own — it unregisters the listener but leaves an
     * already-scheduled [pendingWrite] to fire.
     *
     * Always pair with [resumeMirroring] in a `finally`.
     *
     * Scope: this suppresses the *listener*, i.e. mirrors triggered by Prefs
     * changes. A direct [snapshotNow] call still writes — `SubscriptionStore`
     * does that on its own scope — so a pause is not a hard lock on the file.
     */
    suspend fun pauseMirroring() {
        externalPauseDepth.incrementAndGet()
        cancelScheduledMirror()
    }

    fun resumeMirroring() {
        externalPauseDepth.updateAndGet { current -> if (current > 0) current - 1 else 0 }
    }

    /** For UI feedback: returns true if a Root is set and config.json exists. */
    suspend fun configFileExists(context: Context): Boolean = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val rootUri = FtwRoot.uriString(context)
        val rootDir = FtwRoot.dir(context) ?: return@withContext false
        val file = FtwRoot.child(context, rootDir, FILE_NAME) ?: return@withContext false
        file.isFile
    }

    // ── internals ────────────────────────────────────────────────────────────

    private fun scheduleMirror(context: Context) {
        pendingWrite.getAndSet(null)?.cancel()
        val job = scope.launch {
            delay(DEBOUNCE_MS)
            runCatching { snapshotNow(context) }
                .onFailure { Log.w(TAG, "Mirror to config.json failed", it) }
        }
        pendingWrite.set(job)
    }

    private fun snapshotFromPrefs(context: Context, prefs: Prefs): AppConfig =
        com.vkpdeveloper.ftw.profiles.ProfileStore.foldIntoConfig(context, snapshotLiveFromPrefs(context, prefs))

    @androidx.annotation.VisibleForTesting
    internal fun snapshotLiveFromPrefs(context: Context, prefs: Prefs): AppConfig = AppConfig(
        version = AppConfig.CURRENT_VERSION,
        // Categories are not yet round-tripped through Prefs — keep whatever is
        // already in the file (callers like ensureExists() will pass through
        // defaults if no file existed). When the user wants to add custom
        // categories, they edit config.json directly and tap "Refresh config".
        categories = AppConfig.DEFAULT_CATEGORIES,
        renamedApps = collectRenamedApps(context),
        appAliases = com.vkpdeveloper.ftw.helper.AppAliasController.parse(prefs.appAliasesJson),
        links = LinkController.parse(prefs.savedLinksJson),
        home = HomeConfig(
            appsNum = prefs.homeAppsNum,
            alignment = HomeConfig.gravityToString(prefs.homeAlignment),
            bottomAlignment = prefs.homeBottomAlignment,
            dateTimeVisibility = HomeConfig.dateTimeToString(prefs.dateTimeVisibility),
            showStatusBar = prefs.showStatusBar,
            homeContent = HomeConfig.homeContentToString(prefs.homeContent),
            dockMode = prefs.dockModeEnabled,
            screenTimeEnabled = prefs.screenTimeEnabled,
            timeLine = prefs.homeTimeLine,
            apps = collectHomeApps(prefs),
        ),
        appearance = AppearanceConfig(
            theme = AppearanceConfig.themeToString(prefs.appTheme),
            textSizeScale = prefs.textSizeScale,
            autoShowKeyboard = prefs.autoShowKeyboard,
            font = prefs.appFont,
            ink = prefs.appInk,
            style = prefs.appStyle,
            blur = prefs.glassBlur,
            nowPlaying = prefs.nowPlayingEnabled,
            nextEvent = prefs.eventLineEnabled,
            ordersAndRides = prefs.ordersLineEnabled,
            liveUpdates = prefs.liveLineEnabled,
            currency = com.vkpdeveloper.ftw.finance.CurrencyController.resolve(prefs).let {
                CurrencyConfig(code = it.code, symbol = it.symbol, name = it.displayName)
            },
        ),
        gestures = GesturesConfig(
            swipeDownAction = GesturesConfig.swipeDownActionToString(prefs.swipeDownAction),
        ),
        search = SearchConfig(
            shortcutsEnabled = prefs.drawerShortcutsEnabled,
            shortcutScope = prefs.drawerShortcutScope,
            disabledShortcutPackages = prefs.drawerShortcutDisabledPackages.toList().sorted(),
            enabledShortcutPackages = prefs.drawerShortcutEnabledPackages.toList().sorted(),
            typesOff = prefs.searchTypesOff,
            learn = prefs.searchLearns,
            suggest = prefs.searchSuggests,
            countAllOpens = prefs.searchCountsAllOpens,
            pinned = prefs.searchPinned.toList().sorted(),
            neverSuggest = prefs.searchNeverSuggest.toList().sorted(),
            enterKey = prefs.searchEnterKey,
        ),
        glanceBar = GlanceBarConfig(
            showBattery = prefs.glanceShowBattery,
            showSpend = prefs.glanceShowSpend,
            showAlarm = prefs.glanceShowAlarm,
            showSteps = prefs.glanceShowSteps,
            showCodes = prefs.glanceShowCodes,
            offsetX = prefs.glanceBarOffsetX,
            offsetY = prefs.glanceBarOffsetY,
            itemOrder = prefs.glanceItemOrder.split(",").map { it.trim() },
        ),
        tips = TipsConfig(
            enabled = prefs.tipsEnabled,
        ),
        notifications = NotificationsConfig(
            hideDuringDnd = prefs.hideNotificationsDuringDnd,
            onlyInShade = prefs.notificationsOnlyInShade,
        ),
        offers = OffersConfig(
            enabled = prefs.offersFilterEnabled,
            corrections = com.vkpdeveloper.ftw.offers.OfferCorrections.parse(prefs.offerCorrectionsJson),
        ),
        appLock = AppLockConfig(
            enabled = prefs.appLockEnabled,
            packages = prefs.appLockPackages.sorted(),
        ),
        chatGpt = ChatGptConfig(
            enabled = prefs.chatGptEnabled,
            assistantModel = prefs.assistantModel,
            speakAnswers = prefs.assistantSpeakAnswers,
            model = prefs.chatGptModel,
            reasoningEffort = prefs.chatGptReasoningEffort,
            botName = prefs.chatGptBotName,
            personaPreset = prefs.chatGptPersonaPreset,
            customPersona = prefs.chatGptCustomPersona,
            userName = prefs.chatGptUserName,
        ),
        ai = com.vkpdeveloper.ftw.ai.AiConfig(prefs.aiMode, prefs.aiScopesOff),
        privacy = PrivacyConfig(shareUsage = prefs.shareUsage),
        labs = LabsConfig(
            widgets = prefs.widgetsEnabled,
            agentPointer = prefs.agentPointer,
            devMode = prefs.devMode,
            devApps = prefs.devApps.sorted(),
            devShell = prefs.devShell,
            devDisplay = prefs.devDisplay,
            devMultiDisplay = prefs.devMultiDisplay,
            backgroundRuns = prefs.backgroundRuns,
        ),
        updates = UpdatesConfig(checkAutomatically = prefs.updateAutoCheck),
        focus = FocusConfig(
            blockedApps = com.vkpdeveloper.ftw.helper.DeepModeApps.clean(
                com.vkpdeveloper.ftw.helper.DeepModeApps.chosen(prefs.deepModeBlockedApps),
            ),
            defaultMinutes = com.vkpdeveloper.ftw.helper.DeepModeTime.defaultLength(prefs.deepModeDefaultMinutes),
        ),
        companion = CompanionConfig(
            enabled = prefs.companionEnabled,
            notifications = prefs.companionNotifications,
            notificationsOff = prefs.companionNotificationsOff.sorted(),
            calls = prefs.companionCalls,
            photos = prefs.companionPhotos,
            screenTime = prefs.companionScreenTime,
            nearby = prefs.companionNearby,
            files = prefs.companionFiles,
            clipboard = prefs.companionClipboard,
            dndSync = prefs.companionDndSync,
            notifyDuringDnd = prefs.companionNotifyDuringDnd,
            camera = prefs.companionCamera,
            texts = prefs.companionTexts,
            callLog = prefs.companionCallLog,
            agentActivity = prefs.agentActivity,
        ),
    )

    /**
     * Build the package → custom label map. Only includes packages that are
     * currently installed; renames for uninstalled packages are dropped so
     * they don't accumulate in `config.json` forever.
     */
    private fun applyHomeApps(prefs: Prefs, apps: List<HomeApp>, installed: Set<String>) {
        if (apps.isEmpty()) return
        for (app in apps) {
            if (app.slot !in 1..8) continue
            val isLink = LinkController.idFromEssentialKey(app.pkg) != null
            // A pinned shortcut slot holds its key; it stays while its app is installed.
            val owner = ShortcutKeys.decode(app.pkg)?.first ?: app.pkg
            if (!isLink && installed.isNotEmpty() && owner !in installed) continue
            setHomeSlot(prefs, app.slot, app.label, app.pkg, app.className, app.user)
        }
    }

    private fun setHomeSlot(
        prefs: Prefs,
        slot: Int,
        label: String,
        pkg: String,
        className: String,
        user: String,
    ) {
        when (slot) {
            1 -> { prefs.appName1 = label; prefs.appPackage1 = pkg; prefs.appActivityClassName1 = className; prefs.appUser1 = user }
            2 -> { prefs.appName2 = label; prefs.appPackage2 = pkg; prefs.appActivityClassName2 = className; prefs.appUser2 = user }
            3 -> { prefs.appName3 = label; prefs.appPackage3 = pkg; prefs.appActivityClassName3 = className; prefs.appUser3 = user }
            4 -> { prefs.appName4 = label; prefs.appPackage4 = pkg; prefs.appActivityClassName4 = className; prefs.appUser4 = user }
            5 -> { prefs.appName5 = label; prefs.appPackage5 = pkg; prefs.appActivityClassName5 = className; prefs.appUser5 = user }
            6 -> { prefs.appName6 = label; prefs.appPackage6 = pkg; prefs.appActivityClassName6 = className; prefs.appUser6 = user }
            7 -> { prefs.appName7 = label; prefs.appPackage7 = pkg; prefs.appActivityClassName7 = className; prefs.appUser7 = user }
            8 -> { prefs.appName8 = label; prefs.appPackage8 = pkg; prefs.appActivityClassName8 = className; prefs.appUser8 = user }
        }
    }

    private fun collectHomeApps(prefs: Prefs): List<HomeApp> {
        val out = mutableListOf<HomeApp>()
        for (slot in 1..8) {
            val pkg = prefs.getAppPackage(slot)
            if (pkg.isBlank()) continue
            out += HomeApp(
                slot = slot,
                label = prefs.getAppName(slot),
                pkg = pkg,
                className = prefs.getAppActivityClassName(slot),
                user = prefs.getAppUser(slot),
            )
        }
        return out
    }

    private fun collectRenamedApps(context: Context): Map<String, String> {
        val sp = context.applicationContext.getSharedPreferences("com.vkpdeveloper.ftw", 0)
        return renamedApps(sp.all) { context.packageManager.getApplicationInfo(it, 0) }
    }

    @androidx.annotation.VisibleForTesting
    internal fun renamedApps(stored: Map<String, *>, lookUp: (String) -> Unit): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((key, value) in stored) {
            if (value !is String) continue
            if (value.isBlank()) continue
            if (!key.contains('.')) continue
            try {
                lookUp(key)
            } catch (_: PackageManager.NameNotFoundException) {
                continue
            } catch (_: Exception) {
                // The check failed, which doesn't mean the app is gone: keep its name.
            }
            out[key] = value
        }
        return out
    }

    private fun applyToPrefs(context: Context, prefs: Prefs, config: AppConfig) {
        val installed = installedPackages(context)
        // Home
        prefs.homeAppsNum = config.home.appsNum.coerceIn(0, 8)
        prefs.homeAlignment = HomeConfig.stringToGravity(config.home.alignment)
        prefs.homeBottomAlignment = config.home.bottomAlignment
        prefs.dateTimeVisibility = HomeConfig.stringToDateTime(config.home.dateTimeVisibility)
        prefs.showStatusBar = config.home.showStatusBar
        prefs.homeContent = HomeConfig.stringToHomeContent(config.home.homeContent)
        prefs.dockModeEnabled = config.home.dockMode
        prefs.screenTimeEnabled = config.home.screenTimeEnabled
        prefs.homeTimeLine = config.home.timeLine
        applyHomeApps(prefs, config.home.apps, installed)
        // Appearance
        prefs.appTheme = AppearanceConfig.stringToTheme(config.appearance.theme)
        prefs.textSizeScale = config.appearance.textSizeScale
        prefs.autoShowKeyboard = config.appearance.autoShowKeyboard
        prefs.appFont = config.appearance.font
        prefs.appInk = config.appearance.ink
        prefs.appStyle = config.appearance.style
        prefs.glassBlur = config.appearance.blur
        prefs.nowPlayingEnabled = config.appearance.nowPlaying
        prefs.eventLineEnabled = config.appearance.nextEvent
        prefs.ordersLineEnabled = config.appearance.ordersAndRides
        prefs.liveLineEnabled = config.appearance.liveUpdates
        if (config.appearance.currency.code.isNotBlank()) prefs.appCurrency = config.appearance.currency.code
        // Gestures
        prefs.swipeDownAction = GesturesConfig.stringToSwipeDownAction(config.gestures.swipeDownAction)
        // Search
        prefs.drawerShortcutsEnabled = config.search.shortcutsEnabled
        prefs.drawerShortcutScope = config.search.shortcutScope
        prefs.drawerShortcutDisabledPackages = config.search.disabledShortcutPackages.toSet()
        prefs.drawerShortcutEnabledPackages = config.search.enabledShortcutPackages.toSet()
        prefs.searchTypesOff = config.search.typesOff
        prefs.searchLearns = config.search.learn
        prefs.searchSuggests = config.search.suggest
        prefs.searchCountsAllOpens = config.search.countAllOpens
        prefs.searchPinned = config.search.pinned.toSet()
        prefs.searchNeverSuggest = config.search.neverSuggest.toSet()
        prefs.searchEnterKey = config.search.enterKey
        // Glance bar
        prefs.glanceShowBattery = config.glanceBar.showBattery
        prefs.glanceShowSpend = config.glanceBar.showSpend
        prefs.glanceShowAlarm = config.glanceBar.showAlarm
        prefs.glanceShowSteps = config.glanceBar.showSteps
        prefs.glanceShowCodes = config.glanceBar.showCodes
        prefs.glanceBarOffsetX = config.glanceBar.offsetX
        prefs.glanceBarOffsetY = config.glanceBar.offsetY
        prefs.glanceItemOrder = config.glanceBar.itemOrder.joinToString(",")
        // Tips
        prefs.tipsEnabled = config.tips.enabled
        // Notifications
        prefs.hideNotificationsDuringDnd = config.notifications.hideDuringDnd
        prefs.notificationsOnlyInShade = config.notifications.onlyInShade
        // Offers
        prefs.offersFilterEnabled = config.offers.enabled
        prefs.offerCorrectionsJson = com.vkpdeveloper.ftw.offers.OfferCorrections.serialize(config.offers.corrections)
        // App lock is never applied from a file: every change to it needs the
        // owner's fingerprint. A user-started load gets it from heldBackLock
        // and asks; a background one leaves it.
        // AI
        prefs.chatGptEnabled = config.chatGpt.enabled
        prefs.assistantModel = config.chatGpt.assistantModel
        prefs.assistantSpeakAnswers = config.chatGpt.speakAnswers
        prefs.chatGptModel = config.chatGpt.model
        prefs.chatGptReasoningEffort = config.chatGpt.reasoningEffort
        prefs.chatGptBotName = config.chatGpt.botName
        prefs.chatGptPersonaPreset = config.chatGpt.personaPreset
        prefs.chatGptCustomPersona = config.chatGpt.customPersona
        prefs.chatGptUserName = config.chatGpt.userName
        config.ai?.let {
            prefs.aiMode = it.mode
            prefs.aiScopesOff = it.scopesOff
            // Chat needs AI on.
            if (it.mode != com.vkpdeveloper.ftw.ai.AiMode.ON) prefs.chatGptEnabled = false
        }
        config.privacy?.let { prefs.shareUsage = it.shareUsage }
        config.updates?.let {
            prefs.updateAutoCheck = it.checkAutomatically
            // As the switch does: the periodic check starts or stops.
            com.vkpdeveloper.ftw.update.Updates.onAppStart(context)
        }
        config.focus?.let {
            com.vkpdeveloper.ftw.helper.DeepModeManager.setBlockedApps(context, it.blockedApps.toSet())
            prefs.deepModeDefaultMinutes = it.defaultMinutes
        }
        // Turning Widgets off here removes every placed widget, as the switch does.
        config.labs?.let {
            com.vkpdeveloper.ftw.widgets.WidgetsLab.setEnabled(context, it.widgets)
            val pointerChanged = prefs.agentPointer != it.agentPointer
            prefs.agentPointer = it.agentPointer
            // As the switch does: a pointer already up goes, or one comes while an agent works.
            if (pointerChanged) com.vkpdeveloper.ftw.link.AgentPointer.settingChanged(context)
            val apps = it.devApps.toSet()
            com.vkpdeveloper.ftw.link.DevMode.updateTestApps(context) { apps }
            val devChanged = prefs.devMode != it.devMode || prefs.devShell != it.devShell || prefs.devDisplay != it.devDisplay
            prefs.devMode = it.devMode
            prefs.devShell = it.devShell
            prefs.devDisplay = it.devDisplay
            prefs.devMultiDisplay = it.devMultiDisplay
            val backgroundChanged = prefs.backgroundRuns != it.backgroundRuns
            prefs.backgroundRuns = it.backgroundRuns
            if (backgroundChanged) com.vkpdeveloper.ftw.link.DevDisplay.backgroundChanged(context)
            // As the switches do: computers learn of Dev Mode, and the debugging lane starts or stops.
            if (devChanged) com.vkpdeveloper.ftw.link.DevMode.settingChanged(context)
        }
        config.companion?.let {
            prefs.companionNotifications = it.notifications
            prefs.companionNotificationsOff = it.notificationsOff.toSet()
            prefs.companionCalls = it.calls
            prefs.companionPhotos = it.photos
            prefs.companionScreenTime = it.screenTime
            prefs.companionNearby = it.nearby
            prefs.companionFiles = it.files
            prefs.companionClipboard = it.clipboard
            prefs.companionDndSync = it.dndSync
            prefs.companionNotifyDuringDnd = it.notifyDuringDnd
            prefs.companionCamera = it.camera
            prefs.companionTexts = it.texts
            prefs.companionCallLog = it.callLog
            val activityChanged = prefs.agentActivity != it.agentActivity
            prefs.agentActivity = it.agentActivity
            // As the switch does: a notification already up shows the activity, or stops.
            if (activityChanged) com.vkpdeveloper.ftw.link.AgentActivity.settingChanged(context)
            prefs.companionEnabled = it.enabled
            com.vkpdeveloper.ftw.link.Link.sync(context)
        }
        // Renames: apply only entries whose packages are still installed.
        for ((pkg, label) in config.renamedApps) {
            if (pkg.isBlank() || label.isBlank()) continue
            if (installed.isNotEmpty() && pkg !in installed) continue
            prefs.setAppRenameLabel(pkg, label)
        }
        // Aliases: write through to Prefs + Room + memory, then re-index.
        com.vkpdeveloper.ftw.helper.AppAliasController.applyFromConfig(context, prefs, config.appAliases)
        com.vkpdeveloper.ftw.helper.AppIndex.onAliasesChanged(context)
        config.links?.let { LinkController.applyFromConfig(prefs, it) }
        // After the top-level home is applied: puts the active profile's layer back on top of it.
        com.vkpdeveloper.ftw.profiles.ProfileStore.applyFromConfig(context, prefs, config.profiles)
    }

    private fun writeConfigFile(
        context: Context,
        rootDir: DocumentFile,
        config: AppConfig,
        prefs: Prefs,
        rootUri: String,
        found: DocumentFile? = null,
    ) {
        val existing = found ?: FtwRoot.child(context, rootDir, FILE_NAME)
        val oldText = existing?.takeIf { it.isFile }?.let { file ->
            runCatching {
                context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
        }
        // If a file is on disk we want to preserve its categories list (the
        // user may have customised it) unless we are explicitly resetting.
        val newText = mergeWithExisting(context, oldText, config).toJson().toString(2)
        val target = existing ?: FtwRoot.createFile(context, rootDir, "application/json", FILE_NAME)
            ?: error("Could not create $FILE_NAME")
        if (newText != oldText) {
            context.contentResolver.openOutputStream(target.uri, "wt")?.use {
                it.write(newText.toByteArray())
            } ?: error("Could not write $FILE_NAME")
        }
        updateRefreshMarker(prefs, rootUri, target)
    }

    private fun updateRefreshMarker(prefs: Prefs, rootUri: String, file: DocumentFile) {
        prefs.configFileRootUri = rootUri
        prefs.configFileLastModified = file.lastModified().coerceAtLeast(0L)
    }

    private fun hasExternalChanges(prefs: Prefs, rootUri: String, file: DocumentFile): Boolean {
        val lastModified = file.lastModified().coerceAtLeast(0L)
        return prefs.configFileRootUri != rootUri || prefs.configFileLastModified != lastModified
    }

    private fun currentLock(prefs: Prefs) = AppLockConfig(prefs.appLockEnabled, prefs.appLockPackages.sorted())

    /**
     * The App lock part of [loaded] that differs from what is live, or null
     * when there is none. Loads never apply it. A user-started load asks the
     * owner and applies it on success; a background one leaves it.
     */
    fun heldBackLock(prefs: Prefs, loaded: AppConfig): AppLockConfig? =
        AppLockGate.changedBy(currentLock(prefs), loaded.appLock)

    private suspend fun refreshFromFile(
        context: Context,
        prefs: Prefs,
        rootUri: String,
        rootDir: DocumentFile,
        file: DocumentFile,
        cancelScheduledMirror: Boolean = true,
    ): AppConfig? {
        val text = context.contentResolver.openInputStream(file.uri)
            ?.bufferedReader()
            ?.use { it.readText() }
            ?: return null
        val config = runCatching { AppConfig.fromJson(JSONObject(text)) }
            .onFailure { Log.w(TAG, "Failed to parse config.json", it) }
            .getOrNull()
            ?: return null

        if (cancelScheduledMirror) {
            cancelScheduledMirror()
        }
        mirroringPaused = true
        try {
            applyToPrefs(context, prefs, config)
            updateRefreshMarker(prefs, rootUri, file)
            // Put the live App lock settings back in the file, so it shows
            // what is in force until the owner confirms the change.
            if (heldBackLock(prefs, config) != null) {
                runCatching { writeConfigFile(context, rootDir, snapshotFromPrefs(context, prefs), prefs, rootUri, file) }
                    .onFailure { Log.w(TAG, "Could not write the kept App lock settings back", it) }
            }
        } finally {
            mirroringPaused = false
        }
        runCatching { HabitsRegistry.reload(context) }
        return config
    }

    private suspend fun cancelScheduledMirror() {
        val currentJob = coroutineContext[Job]
        pendingWrite.getAndSet(null)?.let { pending ->
            if (pending !== currentJob) {
                runCatching { pending.cancelAndJoin() }
            }
        }
    }

    private fun mergeWithExisting(
        context: Context,
        oldText: String?,
        next: AppConfig,
    ): AppConfig {
        if (oldText == null) return next
        val existingConfig = runCatching { AppConfig.fromJson(JSONObject(oldText)) }.getOrNull() ?: return next
        // Union renames: keep anything already on disk, let Prefs win on
        // conflict. Pruning of uninstalled packages still happens via
        // collectRenamedApps on the next mirror after refresh.
        val mergedRenames = LinkedHashMap<String, String>().apply {
            putAll(existingConfig.renamedApps)
            putAll(next.renamedApps)
        }
        // Union aliases the same way: keep disk entries, let live Prefs win per package.
        val mergedAliases = LinkedHashMap<String, List<String>>().apply {
            putAll(existingConfig.appAliases)
            putAll(next.appAliases)
        }
        // Merge home apps slot-by-slot: prefs wins where present, existing
        // fills slots that prefs hasn't populated yet.
        val mergedHomeApps = run {
            val bySlot = LinkedHashMap<Int, HomeApp>()
            existingConfig.home.apps.forEach { bySlot[it.slot] = it }
            next.home.apps.forEach { bySlot[it.slot] = it }
            bySlot.values.sortedBy { it.slot }
        }
        val home = next.home.copy(apps = mergedHomeApps)
        return next.copy(
            categories = existingConfig.categories.ifEmpty { next.categories },
            merchantCategories = existingConfig.merchantCategories,
            renamedApps = mergedRenames,
            appAliases = mergedAliases,
            // Live links win once they've been touched; until then keep the file's.
            links = if (Prefs(context).savedLinksJson.isBlank()) existingConfig.links else next.links,
            home = home,
            // Habits are not derived from Prefs; preserve disk state.
            habits = existingConfig.habits,
            profiles = next.profiles ?: existingConfig.profiles,
            ai = next.ai ?: existingConfig.ai,
            privacy = next.privacy ?: existingConfig.privacy,
            updates = next.updates ?: existingConfig.updates,
            focus = next.focus ?: existingConfig.focus,
            companion = next.companion ?: existingConfig.companion,
        )
    }


    private fun installedPackages(context: Context): Set<String> = runCatching {
        context.packageManager.getInstalledApplications(0).map { it.packageName }.toSet()
    }.getOrDefault(emptySet())

    /**
     * Earlier builds wrote `config.json` inside the `finance/` subfolder.
     * If a stale copy is still there and the new location is empty, move
     * it up to the root and delete the legacy file. Best-effort — failures
     * are logged and ignored.
     */
    private fun migrateLegacyLocation(context: Context, rootDir: DocumentFile) {
        if (FtwRoot.child(context, rootDir, FILE_NAME) != null) return
        val finance = FtwRoot.child(context, rootDir, "finance")?.takeIf { it.isDirectory } ?: return
        val legacy = FtwRoot.child(context, finance, FILE_NAME)?.takeIf { it.isFile } ?: return
        runCatching {
            val bytes = context.contentResolver.openInputStream(legacy.uri)?.use { it.readBytes() }
                ?: return@runCatching
            val target = FtwRoot.createFile(context, rootDir, "application/json", FILE_NAME)
                ?: return@runCatching
            context.contentResolver.openOutputStream(target.uri, "wt")?.use { it.write(bytes) }
            legacy.delete()
        }.onFailure { Log.w(TAG, "Failed to migrate legacy config.json", it) }
    }
}

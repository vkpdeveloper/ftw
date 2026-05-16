package com.vkpdeveloper.ftw.config

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.data.Prefs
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

    private const val TAG = "AppConfigStore"
    private const val FILE_NAME = "config.json"
    private const val DEBOUNCE_MS = 500L

    /** Keys whose changes should trigger a mirror to `config.json`. */
    private val TRACKED_KEYS = setOf(
        // home
        "HOME_APPS_NUM",
        "HOME_ALIGNMENT",
        "HOME_BOTTOM_ALIGNMENT",
        "DATE_TIME_VISIBILITY",
        "STATUS_BAR",
        // appearance
        "APP_THEME",
        "TEXT_SIZE_SCALE",
        "AUTO_SHOW_KEYBOARD",
        "DAILY_WALLPAPER",
        // gestures
        "SWIPE_LEFT_ENABLED",
        "SWIPE_RIGHT_ENABLED",
        "SWIPE_DOWN_ACTION",
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pendingWrite = AtomicReference<Job?>(null)
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    @Volatile
    private var mirroringPaused = false

    /**
     * Snapshot Prefs into [AppConfig], creating the JSON file if missing.
     * No-op if no Root is selected.
     */
    suspend fun ensureExists(context: Context): Boolean = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return@withContext false
        val rootDir = rootDirectory(context, Uri.parse(rootUri)) ?: return@withContext false
        migrateLegacyLocation(context, rootDir)
        val existing = rootDir.findFile(FILE_NAME)
        if (existing != null && existing.isFile) return@withContext true
        writeConfigFile(context, rootDir, snapshotFromPrefs(prefs))
        true
    }

    /** Force-overwrite `config.json` with the current Prefs values. */
    suspend fun snapshotNow(context: Context): Boolean = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return@withContext false
        val rootDir = rootDirectory(context, Uri.parse(rootUri)) ?: return@withContext false
        writeConfigFile(context, rootDir, snapshotFromPrefs(prefs))
        true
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
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return@withContext null
        val rootDir = rootDirectory(context, Uri.parse(rootUri)) ?: return@withContext null
        migrateLegacyLocation(context, rootDir)
        val file = rootDir.findFile(FILE_NAME) ?: return@withContext null
        if (!file.isFile) return@withContext null
        val text = context.contentResolver.openInputStream(file.uri)
            ?.bufferedReader()
            ?.use { it.readText() }
            ?: return@withContext null
        val config = runCatching { AppConfig.fromJson(JSONObject(text)) }
            .onFailure { Log.w(TAG, "Failed to parse config.json", it) }
            .getOrNull()
            ?: return@withContext null

        // Drop any in-flight debounced mirror so it cannot stomp the file we
        // just read, then mute the listener while we write into Prefs.
        pendingWrite.getAndSet(null)?.let { runCatching { it.cancelAndJoin() } }
        mirroringPaused = true
        try {
            applyToPrefs(prefs, config)
        } finally {
            mirroringPaused = false
        }
        config
    }

    /** Read just the categories list, falling back to defaults. */
    suspend fun loadCategories(context: Context): List<String> = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
            ?: return@withContext AppConfig.DEFAULT_CATEGORIES
        val rootDir = rootDirectory(context, Uri.parse(rootUri))
            ?: return@withContext AppConfig.DEFAULT_CATEGORIES
        migrateLegacyLocation(context, rootDir)
        val file = rootDir.findFile(FILE_NAME)?.takeIf { it.isFile }
            ?: return@withContext AppConfig.DEFAULT_CATEGORIES
        val text = runCatching {
            context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return@withContext AppConfig.DEFAULT_CATEGORIES
        runCatching { AppConfig.fromJson(JSONObject(text)).categories }
            .getOrDefault(AppConfig.DEFAULT_CATEGORIES)
            .ifEmpty { AppConfig.DEFAULT_CATEGORIES }
    }

    /**
     * Look up a category previously mapped to [merchant] in `config.json`.
     * Match is case-insensitive on the normalized merchant string.
     */
    suspend fun loadMerchantCategory(context: Context, merchant: String): String? = withContext(Dispatchers.IO) {
        val key = merchant.trim().lowercase()
        if (key.isBlank()) return@withContext null
        val prefs = Prefs(context)
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return@withContext null
        val rootDir = rootDirectory(context, Uri.parse(rootUri)) ?: return@withContext null
        val file = rootDir.findFile(FILE_NAME)?.takeIf { it.isFile } ?: return@withContext null
        val text = runCatching {
            context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return@withContext null
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return@withContext null
        val map = json.optJSONObject("merchantCategories") ?: return@withContext null
        // Direct hit on normalized key first; otherwise scan keys case-insensitively.
        map.optString(key).takeIf { it.isNotBlank() }
            ?: map.keys().asSequence().firstOrNull { it.equals(key, ignoreCase = true) }
                ?.let { map.optString(it).takeIf { v -> v.isNotBlank() } }
    }

    /**
     * Persist a merchant→category mapping into `config.json`. Patches only the
     * `merchantCategories` object; all other keys are preserved verbatim, even
     * if they aren't part of the [AppConfig] schema. No-op if no Root is set
     * or the merchant string is blank.
     */
    suspend fun saveMerchantCategory(
        context: Context,
        merchant: String,
        category: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val key = merchant.trim().lowercase()
        if (key.isBlank() || category.isBlank()) return@withContext false
        val prefs = Prefs(context)
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return@withContext false
        val rootDir = rootDirectory(context, Uri.parse(rootUri)) ?: return@withContext false

        // Make sure any in-flight pref mirror finishes before we patch on disk,
        // and pause the listener so this write isn't immediately stomped by a
        // racing snapshot.
        pendingWrite.getAndSet(null)?.let { runCatching { it.cancelAndJoin() } }
        mirroringPaused = true
        try {
            val target = rootDir.findFile(FILE_NAME)?.takeIf { it.isFile }
                ?: run {
                    // No file yet — fall back to creating one from current prefs first.
                    writeConfigFile(context, rootDir, snapshotFromPrefs(prefs))
                    rootDir.findFile(FILE_NAME)?.takeIf { it.isFile } ?: return@withContext false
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
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to save merchant category", t)
            false
        } finally {
            mirroringPaused = false
        }
    }

    /**
     * Start mirroring tracked Pref changes to `config.json`. Idempotent.
     * Call from `MainActivity.onCreate`; pair with [stopMirroring] in
     * `onDestroy`.
     */
    fun startMirroring(context: Context) {
        if (listener != null) return
        val appContext = context.applicationContext
        val prefsFile = appContext.getSharedPreferences("com.vkpdeveloper.ftw", 0)
        val handler = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (mirroringPaused) return@OnSharedPreferenceChangeListener
            if (key == null || key !in TRACKED_KEYS) return@OnSharedPreferenceChangeListener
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

    /** For UI feedback: returns true if a Root is set and config.json exists. */
    suspend fun configFileExists(context: Context): Boolean = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return@withContext false
        val rootDir = rootDirectory(context, Uri.parse(rootUri)) ?: return@withContext false
        val file = rootDir.findFile(FILE_NAME) ?: return@withContext false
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

    private fun snapshotFromPrefs(prefs: Prefs): AppConfig = AppConfig(
        version = AppConfig.CURRENT_VERSION,
        // Categories are not yet round-tripped through Prefs — keep whatever is
        // already in the file (callers like ensureExists() will pass through
        // defaults if no file existed). When the user wants to add custom
        // categories, they edit config.json directly and tap "Refresh config".
        categories = AppConfig.DEFAULT_CATEGORIES,
        home = HomeConfig(
            appsNum = prefs.homeAppsNum,
            alignment = HomeConfig.gravityToString(prefs.homeAlignment),
            bottomAlignment = prefs.homeBottomAlignment,
            dateTimeVisibility = HomeConfig.dateTimeToString(prefs.dateTimeVisibility),
            showStatusBar = prefs.showStatusBar,
        ),
        appearance = AppearanceConfig(
            theme = AppearanceConfig.themeToString(prefs.appTheme),
            textSizeScale = prefs.textSizeScale,
            autoShowKeyboard = prefs.autoShowKeyboard,
            dailyWallpaper = prefs.dailyWallpaper,
        ),
        gestures = GesturesConfig(
            swipeLeftEnabled = prefs.swipeLeftEnabled,
            swipeRightEnabled = prefs.swipeRightEnabled,
            swipeDownAction = GesturesConfig.swipeDownActionToString(prefs.swipeDownAction),
        ),
    )

    private fun applyToPrefs(prefs: Prefs, config: AppConfig) {
        // Home
        prefs.homeAppsNum = config.home.appsNum.coerceIn(0, 8)
        prefs.homeAlignment = HomeConfig.stringToGravity(config.home.alignment)
        prefs.homeBottomAlignment = config.home.bottomAlignment
        prefs.dateTimeVisibility = HomeConfig.stringToDateTime(config.home.dateTimeVisibility)
        prefs.showStatusBar = config.home.showStatusBar
        // Appearance
        prefs.appTheme = AppearanceConfig.stringToTheme(config.appearance.theme)
        prefs.textSizeScale = config.appearance.textSizeScale
        prefs.autoShowKeyboard = config.appearance.autoShowKeyboard
        prefs.dailyWallpaper = config.appearance.dailyWallpaper
        // Gestures
        prefs.swipeLeftEnabled = config.gestures.swipeLeftEnabled
        prefs.swipeRightEnabled = config.gestures.swipeRightEnabled
        prefs.swipeDownAction = GesturesConfig.stringToSwipeDownAction(config.gestures.swipeDownAction)
    }

    private fun writeConfigFile(
        context: Context,
        rootDir: DocumentFile,
        config: AppConfig,
    ) {
        val existing = rootDir.findFile(FILE_NAME)
        // If a file is on disk we want to preserve its categories list (the
        // user may have customised it) unless we are explicitly resetting.
        val merged = mergeWithExisting(context, existing, config)
        val target = existing ?: rootDir.createFile("application/json", FILE_NAME)
            ?: error("Could not create $FILE_NAME")
        context.contentResolver.openOutputStream(target.uri, "wt")?.use {
            it.write(merged.toJson().toString(2).toByteArray())
        } ?: error("Could not write $FILE_NAME")
    }

    private fun mergeWithExisting(
        context: Context,
        existing: DocumentFile?,
        next: AppConfig,
    ): AppConfig {
        if (existing == null || !existing.isFile) return next
        val text = runCatching {
            context.contentResolver.openInputStream(existing.uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return next
        val existingConfig = runCatching { AppConfig.fromJson(JSONObject(text)) }.getOrNull() ?: return next
        return next.copy(
            categories = existingConfig.categories.ifEmpty { next.categories },
            merchantCategories = existingConfig.merchantCategories,
        )
    }

    private fun rootDirectory(context: Context, rootUri: Uri): DocumentFile? {
        val root = DocumentFile.fromTreeUri(context, rootUri) ?: return null
        if (!root.canWrite()) return null
        return root
    }

    /**
     * Earlier builds wrote `config.json` inside the `finance/` subfolder.
     * If a stale copy is still there and the new location is empty, move
     * it up to the root and delete the legacy file. Best-effort — failures
     * are logged and ignored.
     */
    private fun migrateLegacyLocation(context: Context, rootDir: DocumentFile) {
        if (rootDir.findFile(FILE_NAME) != null) return
        val finance = rootDir.findFile("finance")?.takeIf { it.isDirectory } ?: return
        val legacy = finance.findFile(FILE_NAME)?.takeIf { it.isFile } ?: return
        runCatching {
            val bytes = context.contentResolver.openInputStream(legacy.uri)?.use { it.readBytes() }
                ?: return@runCatching
            val target = rootDir.createFile("application/json", FILE_NAME)
                ?: return@runCatching
            context.contentResolver.openOutputStream(target.uri, "wt")?.use { it.write(bytes) }
            legacy.delete()
        }.onFailure { Log.w(TAG, "Failed to migrate legacy config.json", it) }
    }
}

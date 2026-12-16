package com.vkpdeveloper.ftw.backup.archive

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Serialises the `com.vkpdeveloper.ftw` SharedPreferences file to a typed JSON
 * envelope and back.
 *
 * Driven off `SharedPreferences.all` rather than a hand-written key list, which
 * matters because several key families are dynamic and could never be
 * enumerated: app rename labels stored under the raw package name and
 * `PERMISSION_ASKED_AT_*` timestamps. (Search's open counts lived here as
 * `open_count_*` and `tb_*` until they moved to ranker.db; see UsageCodec.
 * Archives that still carry them are folded in by UsageStore after restore.) It also means keys that exist on disk but have no `Prefs` property
 * (the dead `SWIPE_LEFT_ENABLED` family, still listed in
 * `AppConfigStore.TRACKED_KEYS`) round-trip correctly by construction.
 *
 * Envelope shape:
 * ```
 * { "version": 1, "prefsFile": "com.vkpdeveloper.ftw",
 *   "entries": [ { "k": "BUDGET_INCOME", "t": "double_bits", "v": "4636737291354636288" },
 *                { "k": "APP_ALIASES", "t": "string_set", "v": ["com.a"] } ] }
 * ```
 */
object PrefsCodec {

    const val FILE_NAME = "prefs.json"
    private const val VERSION = 1
    private const val PREFS_FILENAME = "com.vkpdeveloper.ftw"

    private const val TYPE_STRING = "string"
    private const val TYPE_INT = "int"
    private const val TYPE_LONG = "long"
    private const val TYPE_FLOAT = "float"
    private const val TYPE_BOOLEAN = "boolean"
    private const val TYPE_STRING_SET = "string_set"
    private const val TYPE_DOUBLE_BITS = "double_bits"

    /**
     * Keys held as `Double.doubleToRawLongBits` by `Prefs`, so they read back as
     * longs. Tagged distinctly to document intent and to leave room for a future
     * format that stores a real JSON double.
     */
    private val DOUBLE_BIT_KEYS = setOf(
        "BUDGET_INCOME",
        "BUDGET_INVESTMENT",
        "BUDGET_RENT",
        "SAVINGS_GOAL",
    )

    /**
     * Never exported and never imported.
     *
     * Four groups. **Device identity** — restoring another device's
     * `FIRST_OPEN_TIME` would trip the `backupRestored` heuristic in
     * `MainActivity.onCreate` and bounce the user back into onboarding; the SAF
     * grant behind `MONEY_LOG_DIRECTORY_URI` dies on uninstall, so this device's
     * own grant must survive. **Mirror bookkeeping** — the `*_FILE_LAST_MODIFIED`
     * / `*_FILE_ROOT_URI` markers must look stale after a restore so the stores
     * re-read from disk instead of clobbering restored files. **Caches and
     * counters** that would be actively wrong on another device or at another
     * time. **App lock**, which only changes after a fingerprint: it comes
     * back through config.json, whose App lock part waits for one.
     *
     * Literal strings on purpose: `Prefs` has at least one constant whose name
     * and value differ (`LAUNCHER_RESTART_TIMESTAMP` holds
     * `"LAUNCHER_RECREATE_TIMESTAMP"`), so deriving these from constant names
     * would silently miss keys.
     */
    private val DENY_KEYS = setOf(
        "CHAT_TOOL_OUTPUTS_STRIPPED",
        "CHAT_CAMERA_ROW_ASKED",
        // the debugging lane's pairing belongs with its key, which stays on this phone
        "DEV_SHELL_PAIRED",
        // device identity / onboarding
        "FIRST_OPEN",
        "FIRST_OPEN_TIME",
        "ONBOARDING_DONE",
        "ONBOARDING_STEP",
        "HOME_TOUR_STEP",
        "CHAT_GPT_PERSONA_ONBOARDING_DONE",
        "MONEY_LOG_DIRECTORY_URI",
        // mirror change-detection markers
        "CONFIG_FILE_LAST_MODIFIED",
        "CONFIG_FILE_ROOT_URI",
        "BUDGET_FILE_LAST_MODIFIED",
        "BUDGET_FILE_ROOT_URI",
        "HABIT_FILE_LAST_MODIFIED",
        "HABIT_FILE_ROOT_URI",
        // transient SMS/transaction queues
        "PENDING_MONEY_TRANSACTIONS_JSON",
        "PROCESSED_MONEY_TRANSACTIONS_JSON",
        // caches and time-of-day counters
        "EXCHANGE_RATES_JSON",
        "EXCHANGE_RATES_LAST_UPDATED",
        "SCREEN_TIME_LAST_UPDATED",
        "LAUNCHER_RECREATE_TIMESTAMP",
        "DEEP_MODE_ACTIVE",
        "DEEP_MODE_STARTED_AT",
        "DEEP_MODE_KEEPS_DND",
        "DEEP_MODE_ENDS_AT",
        "DEEP_MODE_GOAL",
        "DEEP_MODE_TIME_UP_AT",
        "URL_TITLE_CACHE",
        "SHOWN_ON_DAY_OF_YEAR",
        "TIP_INDEX",
        // Control from computers: consent and the switch belong to this phone
        "COMPANION_CONTROL",
        "COMPANION_CONTROL_CONSENT",
        // what this phone's own Live updates switch said, and its one-time notice
        "LIVE_UPDATES_PROMPT_DONE",
        "LIVE_UPDATES_REFUSED",
        // this device's Drive/backup state
        "DRIVE_ACCOUNT_EMAIL",
        // Retired with the old browser-based OAuth flow. Kept deny-listed so a
        // leftover value on an existing install never round-trips into a backup.
        "DRIVE_AUTH_PENDING_JSON",
        // Retired hidden-apps feature. Deny-listed so an old backup never
        // re-hides apps on restore.
        "HIDDEN_APPS",
        "HIDDEN_APPS_UPDATED",
        "FIRST_HIDE",
        "BACKUP_DAILY_ENABLED",
        "BACKUP_STATUS",
        "BACKUP_PROGRESS_PERCENT",
        "BACKUP_LAST_AT",
        "BACKUP_LAST_SIZE_BYTES",
        "BACKUP_LAST_ERROR",
        "BACKUP_LAST_CONTENT_HASH",
        "BACKUP_LAST_DRIVE_FILE_ID",
        "BACKUP_LAST_SUCCESS_DAY",
        "PENDING_MESSAGE_CHECK",
        // App lock
        "APP_LOCK_ENABLED",
        "APP_LOCK_PACKAGES",
    )

    private val DENY_PREFIXES = listOf("PERMISSION_ASKED_AT_", "TIP_LAST_SHOWN_")

    private fun isDenied(key: String): Boolean =
        key in DENY_KEYS || DENY_PREFIXES.any(key::startsWith)

    /** Number of keys the export will carry, for the manifest's `counts`. */
    fun exportedKeyCount(context: Context): Int =
        prefsOf(context).all.keys.count { !isDenied(it) }

    fun export(context: Context): String {
        val entries = JSONArray()
        prefsOf(context).all
            .filterKeys { !isDenied(it) }
            // Stable ordering keeps the content hash stable across runs, which is
            // what lets an unchanged device skip its daily upload.
            .toSortedMap()
            .forEach { (key, value) ->
                encode(key, value)?.let(entries::put)
            }
        return JSONObject()
            .put("version", VERSION)
            .put("prefsFile", PREFS_FILENAME)
            .put("entries", entries)
            .toString(2)
    }

    /**
     * Apply an exported envelope. Keys already on the device but absent from the
     * archive are left alone — this merges rather than wipes, so device-local
     * settings the backup never knew about survive.
     */
    fun import(context: Context, text: String) {
        val json = JSONObject(text)
        val version = json.optInt("version", 0)
        if (version > VERSION) {
            throw IncompatibleBackupException(
                "This backup's settings were written by a newer version of CalmOS.",
            )
        }
        val entries = json.optJSONArray("entries") ?: return
        val editor = prefsOf(context).edit()
        for (index in 0 until entries.length()) {
            val entry = entries.optJSONObject(index) ?: continue
            val key = entry.optString("k").takeIf(String::isNotBlank) ?: continue
            if (isDenied(key)) continue
            decodeInto(editor, key, entry.optString("t"), entry.opt("v"))
        }
        // commit(), not apply(): the write must be durable before the restore
        // moves on to re-reading config.json.
        //
        // Note this does NOT make listener callbacks synchronous — off the main
        // thread, SharedPreferencesImpl posts them to the main looper either
        // way. The mirror is kept off the restored files by
        // AppConfigStore.pauseMirroring plus the zeroed change-detection
        // markers, not by this call.
        editor.commit()
    }

    private fun encode(key: String, value: Any?): JSONObject? {
        val type = when {
            value is Set<*> -> TYPE_STRING_SET
            value is Boolean -> TYPE_BOOLEAN
            value is Int -> TYPE_INT
            value is Float -> TYPE_FLOAT
            value is Long -> if (key in DOUBLE_BIT_KEYS) TYPE_DOUBLE_BITS else TYPE_LONG
            value is String -> TYPE_STRING
            else -> return null
        }
        val encoded: Any = when (type) {
            TYPE_STRING_SET -> JSONArray().apply {
                (value as Set<*>).filterIsInstance<String>().sorted().forEach(::put)
            }
            // Longs go out as strings. 4636737291354636288 exceeds 2^53, so any
            // consumer that treats it as a JSON number would silently corrupt
            // the budget figures it encodes.
            TYPE_LONG, TYPE_DOUBLE_BITS -> value.toString()
            else -> value as Any
        }
        return JSONObject().put("k", key).put("t", type).put("v", encoded)
    }

    private fun decodeInto(
        editor: android.content.SharedPreferences.Editor,
        key: String,
        type: String,
        value: Any?,
    ) {
        if (value == null) return
        when (type) {
            TYPE_STRING -> editor.putString(key, value.toString())
            TYPE_BOOLEAN -> editor.putBoolean(key, value.toString().toBoolean())
            TYPE_INT -> value.toString().toIntOrNull()?.let { editor.putInt(key, it) }
            TYPE_FLOAT -> value.toString().toFloatOrNull()?.let { editor.putFloat(key, it) }
            // Both land as putLong: byte-identical to what Prefs wrote, so the
            // doubleToRawLongBits round-trip is exact without this codec ever
            // having to know about doubles.
            TYPE_LONG, TYPE_DOUBLE_BITS -> value.toString().toLongOrNull()?.let { editor.putLong(key, it) }
            TYPE_STRING_SET -> {
                val array = value as? JSONArray ?: return
                val set = (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
                editor.putStringSet(key, set.toSet())
            }
        }
    }

    private fun prefsOf(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_FILENAME, 0)
}

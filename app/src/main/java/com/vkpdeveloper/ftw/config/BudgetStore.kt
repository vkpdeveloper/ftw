package com.vkpdeveloper.ftw.config

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.SubscriptionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/**
 * Mirrors budget-planning state to `<root>/finance/budget.json` so that a
 * reinstall can recover income / investment / rent / fixed payments / reminder
 * settings by re-picking the SAF root.
 *
 * Pattern matches [AppConfigStore]: tracked Prefs writes trigger a debounced
 * mirror; [refresh] reads disk and replays it into Prefs.
 */
object BudgetStore {

    private const val TAG = "BudgetStore"
    private const val FINANCE_DIR = "finance"
    private const val FILE_NAME = "budget.json"
    private const val DEBOUNCE_MS = 500L

    private val TRACKED_KEYS = setOf(
        "BUDGET_INCOME",
        "BUDGET_INVESTMENT",
        "BUDGET_RENT",
        "BUDGET_FIXED_PAYMENTS_JSON",
        "BUDGET_REMINDER_ENABLED",
        "BUDGET_REMINDER_DAY",
        "SAVINGS_GOAL",
        "SAVINGS_ENTRIES_JSON",
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pendingWrite = AtomicReference<Job?>(null)
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    @Volatile
    private var mirroringPaused = false

    /**
     * External pauses, counted separately from [mirroringPaused] so an internal
     * method's `finally` can't clear a caller's pause. See
     * [com.vkpdeveloper.ftw.config.AppConfigStore.pauseMirroring].
     */
    private val externalPauseDepth = java.util.concurrent.atomic.AtomicInteger(0)

    /** Create `budget.json` from current prefs if it's missing. No-op without Root. */
    suspend fun ensureExists(context: Context): Boolean = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val financeDir = financeDir(context, prefs) ?: return@withContext false
        val existing = financeDir.findFile(FILE_NAME)
        if (existing != null && existing.isFile) return@withContext true
        writeBudgetFile(context, financeDir, snapshotFromPrefs(context, prefs), prefs)
        true
    }

    /** Force overwrite `budget.json` with the current prefs values. */
    suspend fun snapshotNow(context: Context): Boolean = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val financeDir = financeDir(context, prefs) ?: return@withContext false
        writeBudgetFile(context, financeDir, snapshotFromPrefs(context, prefs), prefs)
        true
    }

    suspend fun refreshIfChanged(context: Context): Boolean = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val financeDir = financeDir(context, prefs) ?: return@withContext false
        val file = financeDir.findFile(FILE_NAME)?.takeIf { it.isFile } ?: return@withContext false
        val lastModified = file.lastModified().coerceAtLeast(0L)
        if (prefs.budgetFileRootUri == prefs.moneyLogDirectoryUri && prefs.budgetFileLastModified == lastModified) {
            return@withContext false
        }
        refresh(context)
    }

    /**
     * Read `budget.json` and apply to Prefs. Returns true if the file was
     * read and applied. Safe to call on every launch — the listener is muted
     * during apply so it doesn't trigger a self-mirror.
     */
    suspend fun refresh(context: Context): Boolean = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val financeDir = financeDir(context, prefs) ?: return@withContext false
        val file = financeDir.findFile(FILE_NAME)?.takeIf { it.isFile } ?: return@withContext false
        val text = runCatching {
            context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return@withContext false
        val snapshot = runCatching { BudgetSnapshot.fromJson(JSONObject(text)) }
            .onFailure { Log.w(TAG, "Failed to parse budget.json", it) }
            .getOrNull()
            ?: return@withContext false

        pendingWrite.getAndSet(null)?.let { runCatching { it.cancelAndJoin() } }
        mirroringPaused = true
        try {
            applyToPrefs(prefs, snapshot)
            updateRefreshMarker(prefs, file)
        } finally {
            mirroringPaused = false
        }
        true
    }

    fun startMirroring(context: Context) {
        if (listener != null) return
        val appContext = context.applicationContext
        val prefsFile = appContext.getSharedPreferences("com.vkpdeveloper.ftw", 0)
        val handler = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (mirroringPaused || externalPauseDepth.get() > 0) return@OnSharedPreferenceChangeListener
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

    /**
     * Mute the mirror and cancel any queued snapshot, so a bulk Prefs write
     * cannot race the `budget.json` it belongs with. See
     * [com.vkpdeveloper.ftw.config.AppConfigStore.pauseMirroring]. Always pair
     * with [resumeMirroring] in a `finally`.
     */
    suspend fun pauseMirroring() {
        externalPauseDepth.incrementAndGet()
        val current = coroutineContext[Job]
        pendingWrite.getAndSet(null)?.let { pending ->
            // Never join our own job — the mirror calls snapshotNow, so a future
            // caller from inside that path would otherwise deadlock on itself.
            if (pending !== current) runCatching { pending.cancelAndJoin() }
        }
    }

    fun resumeMirroring() {
        externalPauseDepth.updateAndGet { current -> if (current > 0) current - 1 else 0 }
    }

    // ── internals ────────────────────────────────────────────────────────────

    private fun scheduleMirror(context: Context) {
        pendingWrite.getAndSet(null)?.cancel()
        val job = scope.launch {
            delay(DEBOUNCE_MS)
            runCatching { snapshotNow(context) }
                .onFailure { Log.w(TAG, "Mirror to budget.json failed", it) }
        }
        pendingWrite.set(job)
    }

    private fun snapshotFromPrefs(context: Context, prefs: Prefs): BudgetSnapshot = BudgetSnapshot(
        income = prefs.budgetIncome,
        investment = prefs.budgetInvestment,
        rent = prefs.budgetRent,
        fixedPaymentsJson = prefs.budgetFixedPaymentsJson,
        reminderEnabled = prefs.budgetReminderEnabled,
        reminderDay = prefs.budgetReminderDay,
        savingsGoal = prefs.savingsGoal,
        savingsEntriesJson = prefs.savingsEntriesJson,
        subscriptionsTotal = SubscriptionStore.read(context).filter { !it.deleted }.sumOf { it.amount },
    )

    private fun applyToPrefs(prefs: Prefs, s: BudgetSnapshot) {
        prefs.budgetIncome = s.income
        prefs.budgetInvestment = s.investment
        prefs.budgetRent = s.rent
        prefs.budgetFixedPaymentsJson = s.fixedPaymentsJson
        prefs.budgetReminderEnabled = s.reminderEnabled
        prefs.budgetReminderDay = s.reminderDay.coerceIn(1, 28)
        prefs.savingsGoal = s.savingsGoal
        prefs.savingsEntriesJson = s.savingsEntriesJson
    }

    private fun writeBudgetFile(
        context: Context,
        financeDir: DocumentFile,
        snapshot: BudgetSnapshot,
        prefs: Prefs,
    ) {
        val existing = financeDir.findFile(FILE_NAME)
        val target = existing ?: financeDir.createFile("application/json", FILE_NAME)
            ?: error("Could not create $FILE_NAME")
        context.contentResolver.openOutputStream(target.uri, "wt")?.use {
            it.write(snapshot.toJson().toString(2).toByteArray())
        } ?: error("Could not write $FILE_NAME")
        updateRefreshMarker(prefs, target)
    }

    private fun updateRefreshMarker(prefs: Prefs, file: DocumentFile) {
        prefs.budgetFileRootUri = prefs.moneyLogDirectoryUri
        prefs.budgetFileLastModified = file.lastModified().coerceAtLeast(0L)
    }

    private fun financeDir(context: Context, prefs: Prefs): DocumentFile? {
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return null
        val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUri)) ?: return null
        if (!root.canWrite()) return null
        val existing = root.findFile(FINANCE_DIR)
        if (existing != null && existing.isDirectory) return existing
        return root.createDirectory(FINANCE_DIR)
    }
}

private data class BudgetSnapshot(
    val income: Double,
    val investment: Double,
    val rent: Double,
    val fixedPaymentsJson: String,
    val reminderEnabled: Boolean,
    val reminderDay: Int,
    val savingsGoal: Double,
    val savingsEntriesJson: String,
    val subscriptionsTotal: Double,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("income", income)
        .put("investment", investment)
        .put("rent", rent)
        .put("fixedPayments", parseArray(fixedPaymentsJson))
        .put("reminderEnabled", reminderEnabled)
        .put("reminderDay", reminderDay)
        .put("savingsGoal", savingsGoal)
        .put("savingsEntries", parseArray(savingsEntriesJson))
        .put("subscriptionsTotal", subscriptionsTotal)

    private fun parseArray(raw: String): JSONArray =
        runCatching { JSONArray(raw) }.getOrDefault(JSONArray())

    companion object {
        fun fromJson(json: JSONObject): BudgetSnapshot = BudgetSnapshot(
            income = json.optDouble("income", 0.0),
            investment = json.optDouble("investment", 0.0),
            rent = json.optDouble("rent", 0.0),
            fixedPaymentsJson = (json.optJSONArray("fixedPayments") ?: JSONArray()).toString(),
            reminderEnabled = json.optBoolean("reminderEnabled", false),
            reminderDay = json.optInt("reminderDay", 5).coerceIn(1, 28),
            savingsGoal = json.optDouble("savingsGoal", 0.0),
            savingsEntriesJson = (json.optJSONArray("savingsEntries") ?: JSONArray()).toString(),
            subscriptionsTotal = json.optDouble("subscriptionsTotal", 0.0),
        )
    }
}

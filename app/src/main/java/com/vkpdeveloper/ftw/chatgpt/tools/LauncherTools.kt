package com.vkpdeveloper.ftw.chatgpt.tools

import android.app.AlarmManager
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.finance.spents.SpentsRepository
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.wellbeing.FocusSentence
import com.vkpdeveloper.ftw.helper.HealthSteps
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.helper.appUsagePermissionGranted
import com.vkpdeveloper.ftw.helper.usageStats.EventLogWrapper
import com.vkpdeveloper.ftw.ranker.RankerDatabase
import com.vkpdeveloper.ftw.storage.FtwRoot
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * The launcher half of the tool catalog: what the phone has been doing, and the
 * few things FTW can already make it do.
 *
 * Everything here wraps a capability the launcher itself already uses, so no
 * tool adds a permission the user has not already granted. Where a capability
 * needs a permission that may be missing (usage access, notification policy,
 * accessibility), the tool returns a typed error naming the missing grant
 * rather than silently reporting zeros.
 */
internal class LauncherTools(private val context: Context) {

    // ── Screen time ───────────────────────────────────────────────────────

    suspend fun getScreenTime(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "start_date", "end_date", "limit")
        val range = ToolInput.dateRange(
            args.requiredString("start_date"),
            args.requiredString("end_date"),
            maxDays = MAX_USAGE_RANGE_DAYS,
        )
        val limit = args.requiredInt("limit", 1, MAX_USAGE_APP_ROWS)
        requireUsageAccess()

        val start = ToolInput.startOfDayMillis(range.start)
        // The event log cannot see the future, so a range ending today stops now.
        val end = minOf(ToolInput.endOfDayMillis(range.end), System.currentTimeMillis())
        if (end <= start) {
            throw ToolInputException("invalid_date_range", "That range has not started yet.")
        }

        val wrapper = EventLogWrapper(context)
        val stats = wrapper.aggregateForegroundStats(wrapper.getForegroundStatsByTimestamps(start, end))
        val totalMs = stats.sumOf { it.timeUsed }
        val byPackage = stats
            .groupBy { it.applicationId }
            .mapValues { (_, rows) -> rows.sumOf { it.timeUsed } }
            .entries
            .sortedByDescending { it.value }

        val labels = appLabels()
        return JSONObject()
            .put("start_date", range.start)
            .put("end_date", range.end)
            .put("total_minutes", totalMs.toMinutes())
            .put("app_count", byPackage.size)
            .put("apps", JSONArray().apply {
                byPackage.take(limit).forEach { (packageName, usedMs) ->
                    put(JSONObject()
                        .put("package", packageName.safeText(200))
                        .put("label", (labels[packageName] ?: packageName).safeText(120))
                        .put("minutes", usedMs.toMinutes()))
                }
            })
            .put("truncated", byPackage.size > limit)
            .put("note", "Foreground time measured from the system event log. Days before the log's retention window (about 10 days on most devices) return nothing.")
    }

    // ── Usage patterns ────────────────────────────────────────────────────

    suspend fun getAppUsagePatterns(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "limit")
        val limit = args.requiredInt("limit", 1, MAX_USAGE_APP_ROWS)
        val prefs = Prefs(context)
        val labels = appLabels()
        val installed = labels.keys

        val opened = installed
            .map { it to prefs.getAppOpenCount(it) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }

        val neverOpened = installed.filter { prefs.getAppOpenCount(it) == 0 }.sorted()

        val transitions = runCatching {
            RankerDatabase.getInstance(context)
                .transitionDao()
                .topTransitions(minCount = MIN_TRANSITION_COUNT, limit = MAX_TRANSITION_ROWS)
        }.getOrDefault(emptyList())

        return JSONObject()
            .put("top_apps", JSONArray().apply {
                opened.take(limit).forEach { (packageName, count) ->
                    val buckets = JSONObject()
                    TIME_BUCKETS.forEachIndexed { index, name ->
                        buckets.put(name, prefs.getTimeBucketOpenCount(packageName, index))
                    }
                    put(JSONObject()
                        .put("package", packageName.safeText(200))
                        .put("label", (labels[packageName] ?: packageName).safeText(120))
                        .put("open_count", count)
                        .put("opens_by_time_of_day", buckets))
                }
            })
            .put("tracked_app_count", opened.size)
            // The launcher only counts opens it dispatched itself, so "never
            // opened" means "never opened from FTW", not "never used".
            .put("never_opened_from_ftw", JSONArray().apply {
                neverOpened.take(MAX_NEGLECTED_ROWS).forEach { packageName ->
                    put(JSONObject()
                        .put("package", packageName.safeText(200))
                        .put("label", (labels[packageName] ?: packageName).safeText(120)))
                }
            })
            .put("never_opened_count", neverOpened.size)
            .put("app_chains", JSONArray().apply {
                transitions.forEach { record ->
                    put(JSONObject()
                        .put("from", itemLabel(record.previousItem, labels))
                        .put("to", itemLabel(record.nextItem, labels))
                        .put("count", record.count))
                }
            })
            .put("time_buckets", JSONArray().apply { TIME_BUCKETS.forEach { put(it) } })
            .put("note", "Open counts and chains come from FTW's own launches, so apps opened from a notification or another launcher are undercounted.")
    }

    // ── Installed apps ────────────────────────────────────────────────────

    suspend fun listInstalledApps(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "query", "limit")
        val query = args.optionalString("query", maxLength = 80)
        val limit = args.requiredInt("limit", 1, MAX_APP_ROWS)

        val prefs = Prefs(context)
        AppAliasController.ensureLoaded(context)
        AppIndex.apps(context)

        val matched = AppIndex.snapshot()
            .filter { indexed -> query == null || AppIndex.matchScore(indexed, query) > 0 }
            .sortedWith(
                if (query == null) compareBy { it.model.appLabel.lowercase(Locale.getDefault()) }
                else compareByDescending { AppIndex.matchScore(it, query) },
            )

        return JSONObject()
            .put("apps", JSONArray().apply {
                matched.take(limit).forEach { indexed ->
                    val model = indexed.model
                    put(JSONObject()
                        .put("package", model.appPackage.safeText(200))
                        .put("label", model.appLabel.safeText(120))
                        .put("work_profile", model.user != android.os.Process.myUserHandle())
                        .put("open_count", prefs.getAppOpenCount(model.appPackage))
                        .put("aliases", JSONArray().apply {
                            AppAliasController.aliasesFor(model.appPackage).take(MAX_ALIAS_ROWS)
                                .forEach { put(it.safeText(60)) }
                        }))
                }
            })
            .put("match_count", matched.size)
            .put("truncated", matched.size > limit)
    }

    // ── System commands ───────────────────────────────────────────────────

    fun runSystemCommand(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "command")
        val command = args.requiredString("command", maxLength = 40)
        if (command !in ChatGptToolCatalog.SYSTEM_COMMANDS) {
            throw ToolInputException("invalid_command", "That system command is not exposed.")
        }
        // deep_mode_off is handled by set_deep_mode, which also records the
        // session; routing it through here would end the block without one.
        if (command == SystemCommandHelper.ID_DEEP_MODE_OFF || command == SystemCommandHelper.ID_DEEP_MODE_ON) {
            throw ToolInputException("invalid_command", "Use set_deep_mode to start or end a focus block.")
        }
        val performed = SystemCommandHelper.perform(context, command)
        if (!performed) {
            throw ToolInputException(
                "command_unavailable",
                "FTW could not run $command. It needs a permission the user has not granted yet " +
                    "(accessibility for lock, screenshot, and panels; notification policy access for Do Not Disturb). " +
                    "FTW has opened the matching settings screen.",
            )
        }
        return JSONObject()
            .put("performed", true)
            .put("command", command)
            .put("left_launcher", SystemCommandHelper.launchesExternalUi(command))
    }

    // ── Deep mode ─────────────────────────────────────────────────────────

    fun setDeepMode(input: JSONObject): JSONObject {
        // Older callers (the assistant fast path) send only active and description.
        val args = JSONObject(input.toString()).apply {
            if (!has("minutes")) put("minutes", JSONObject.NULL)
            if (!has("allowed_apps")) put("allowed_apps", JSONArray())
        }
        ToolInput.requireOnlyKeys(args, "active", "description", "minutes", "allowed_apps")
        val active = args.requiredBoolean("active")
        val description = args.optionalString("description", maxLength = MAX_DEEP_DESCRIPTION_LENGTH)
        val plannedMinutes = args.optionalInt("minutes", 1, FocusSentence.MAX_MINUTES)
        val launchable = context.getSystemService(android.content.pm.LauncherApps::class.java)
            .getActivityList(null, android.os.Process.myUserHandle())
            .map { it.applicationInfo.packageName }
            .toSet()
        val allowed = if (args.isNull("allowed_apps")) emptySet() else {
            args.requiredStringArray("allowed_apps", 0, 12, 200).filter { it in launchable }.toSet()
        }
        val wasActive = DeepModeManager.isActive(context)

        if (active) {
            if (wasActive) {
                return JSONObject()
                    .put("written", false)
                    .put("active", true)
                    .put("note", "A focus block was already running, so nothing changed.")
            }
            val endsAt = plannedMinutes?.let { System.currentTimeMillis() + it * 60_000L }
            if (!DeepModeManager.enable(context, endsAt, allowed, description)) {
                throw ToolInputException(
                    "deep_mode_unavailable",
                    "Deep mode needs notification policy access. FTW has opened that settings screen.",
                )
            }
            return JSONObject()
                .put("written", true)
                .put("active", true)
                .putNullable("ends_at", endsAt?.let(FocusSentence::clock))
                .put("allowed_apps", JSONArray(allowed.toList()))
        }

        if (!wasActive) {
            return JSONObject()
                .put("written", false)
                .put("active", false)
                .put("note", "No focus block was running, so nothing changed.")
        }
        val startedAt = Prefs(context).deepModeStartedAt
        DeepModeManager.disable(context, description.orEmpty())
        val minutes = if (startedAt > 0L) ((System.currentTimeMillis() - startedAt) / 60_000L).toInt() else 0
        return JSONObject()
            .put("written", true)
            .put("active", false)
            .put("session_minutes", minutes)
            .putNullable("description", description)
    }

    fun getDeepWorkHistory(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "limit")
        val limit = args.requiredInt("limit", 1, MAX_DEEP_SESSION_ROWS)
        val sessions = DeepModeManager.readSessions(context)
        val recent = sessions.takeLast(limit).asReversed()
        val prefs = Prefs(context)
        val runningSince = prefs.deepModeStartedAt.takeIf { it > 0L && prefs.deepModeActive }
        return JSONObject()
            .put("active", DeepModeManager.isActive(context))
            .putNullable("active_since_epoch_ms", runningSince)
            .put("total_recorded_sessions", sessions.size)
            .put("total_recorded_minutes", sessions.sumOf { it.totalMinutes })
            .put("sessions", JSONArray().apply {
                recent.forEach { session ->
                    put(JSONObject()
                        .put("started_at", session.startedAt.safeText(40))
                        .putNullable("ended_at", session.endedAt?.safeText(40))
                        .put("total_minutes", session.totalMinutes)
                        .putNullable("description", session.description?.safeText(MAX_DEEP_DESCRIPTION_LENGTH)))
                }
            })
            .put("truncated", sessions.size > limit)
    }

    // ── Device glance ─────────────────────────────────────────────────────

    suspend fun getDeviceGlance(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args)
        val prefs = Prefs(context)
        val glance = JSONObject()
            .putNullable("battery_percent", batteryPercent())
            .putNullable("charging", charging())
            .putNullable("next_alarm_epoch_ms", nextAlarmMillis())
            .put("deep_mode_active", DeepModeManager.isActive(context))

        if (FtwRoot.dir(context) != null) {
            val today = ToolInput.today()
            runCatching {
                SpentsRepository(context).syncAll()
                SpentsDatabase.getInstance(context).spentsDao().observeDailySpend(today).first()
            }.onSuccess { glance.put("spend_today", it) }
        }

        runCatching { HealthSteps.readTodaySteps(context) }.getOrNull()?.let { glance.put("steps_today", it) }

        if (usageAccessGranted()) {
            runCatching {
                val wrapper = EventLogWrapper(context)
                val start = ToolInput.startOfDayMillis(ToolInput.today())
                wrapper.aggregateSimpleUsageStats(
                    wrapper.aggregateForegroundStats(
                        wrapper.getForegroundStatsByTimestamps(start, System.currentTimeMillis()),
                    ),
                )
            }.onSuccess { glance.put("screen_time_minutes_today", it.toMinutes()) }
        }

        return glance
    }

    // ── Steps ─────────────────────────────────────────────────────────────

    suspend fun getSteps(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args)
        if (!HealthSteps.isAvailable(context)) {
            throw ToolInputException(
                "health_connect_unavailable",
                "Health Connect is ${HealthSteps.sdkStatusLabel(context)} on this device.",
            )
        }
        if (!HealthSteps.hasPermission(context)) {
            throw ToolInputException(
                "health_permission_missing",
                "FTW has not been granted Health Connect step access. The user can grant it in FTW settings.",
            )
        }
        val steps = HealthSteps.readTodaySteps(context)
            ?: throw ToolInputException("steps_unavailable", "Health Connect returned no step data.")
        return JSONObject()
            .put("date", ToolInput.today())
            .put("steps", steps)
            .put("note", "FTW reads today's steps only; earlier days are not available.")
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private suspend fun appLabels(): Map<String, String> {
        AppIndex.apps(context)
        return AppIndex.snapshot().associate { it.model.appPackage to it.model.appLabel }
    }

    /** Ranker item ids are package names for apps and `type:value` otherwise. */
    private fun itemLabel(itemId: String, labels: Map<String, String>): String =
        (labels[itemId] ?: itemId.substringBefore(':')).safeText(120)

    private fun usageAccessGranted(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            runCatching { context.appUsagePermissionGranted() }.getOrDefault(false)

    private fun requireUsageAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw ToolInputException("usage_access_unsupported", "Screen time needs Android 10 or newer.")
        }
        if (!usageAccessGranted()) {
            throw ToolInputException(
                "usage_access_missing",
                "FTW does not have usage access yet. The user can grant it in Android settings under Special app access.",
            )
        }
    }

    private fun batteryPercent(): Int? {
        val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return null
        return manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
    }

    private fun charging(): Boolean? {
        val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        return manager.isCharging
    }

    private fun nextAlarmMillis(): Long? {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
        return manager.nextAlarmClock?.triggerTime?.takeIf { it > System.currentTimeMillis() }
    }

    private fun Long.toMinutes(): Long = this / 60_000L

    companion object {
        /** Named for the model, in the same order as Prefs' 0-3 bucket indexes. */
        val TIME_BUCKETS = listOf("night_00_06", "morning_06_12", "afternoon_12_18", "evening_18_24")

        private const val MAX_USAGE_RANGE_DAYS = 31
        private const val MAX_USAGE_APP_ROWS = 30
        private const val MAX_APP_ROWS = 50
        private const val MAX_ALIAS_ROWS = 5
        private const val MAX_NEGLECTED_ROWS = 20
        private const val MAX_TRANSITION_ROWS = 15
        private const val MIN_TRANSITION_COUNT = 2
        private const val MAX_DEEP_SESSION_ROWS = 50
        const val MAX_DEEP_DESCRIPTION_LENGTH = 200
    }
}

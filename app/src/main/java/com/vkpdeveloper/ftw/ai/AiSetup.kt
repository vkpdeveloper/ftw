package com.vkpdeveloper.ftw.ai

import android.app.usage.UsageStatsManager
import android.content.Context
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.ui.compose.screens.home.Essentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Set up FTW by talking (N76). The person describes how they use their phone;
 * AI proposes Essentials, apps to pause and settings, grounded in the apps
 * actually installed (and last week's use, when usage access is already on).
 * Nothing changes until the person ticks rows and taps Apply. Settings go
 * through the same checks as N75 ([AiSettingsChanges]); one receipt undoes
 * the whole set.
 */
object AiSetup {
    sealed interface Change {
        val line: String
    }

    data class AddEssential(val app: AppModel) : Change {
        override val line get() = "Essentials: add ${app.appLabel}"
    }

    data class Pause(val app: AppModel) : Change {
        override val line get() = "Pause ${app.appLabel}"
    }

    data class Setting(val change: JSONObject, override val line: String) : Change

    /** Asks AI for a setup and returns the rows to show, or throws with a plain message. */
    suspend fun propose(context: Context, description: String, apps: List<AppModel>, canPause: Boolean): List<Change> {
        val app = context.applicationContext
        val prefs = Prefs(app)
        val config = AppConfigStore.live(app)
        val essentials = Essentials.list(prefs).map { it.pkg }.toSet()
        val paused = PausedAppsStore(app).packages
        val facts = JSONObject()
            .put("installedApps", JSONArray().apply { apps.distinctBy { it.appPackage }.forEach { put("${it.appLabel} = ${it.appPackage}") } })
            .put("essentials", JSONArray(essentials.toList()))
            .put("essentialsFree", (Essentials.MAX - essentials.size).coerceAtLeast(0))
            .put("paused", JSONArray(paused.toList()))
            .put("canPause", canPause)
            .put("mostUsedLastWeek", JSONArray(mostUsed(app)))
            .put("settings", AiSettingsChanges.readable(config))
        val text = StringBuilder()
        withTimeout(TIMEOUT_MS) {
            AiClient(app, AiSurface.SETUP).stream(
                CodexResponseRequest(
                    model = prefs.chatGptModel,
                    instructions = INSTRUCTIONS,
                    input = listOf(CodexInputItem.Message("user", "$facts\n\nHow I use my phone: $description")),
                    toolDefinitions = JSONArray(),
                    reasoningEffort = "low",
                    promptCacheKey = CACHE_KEY,
                ),
                sent = listOf("Your installed apps", "Your FTW settings"),
            ).collect { event ->
                when (event) {
                    is CodexStreamEvent.TextDelta -> text.append(event.text)
                    is CodexStreamEvent.Failed -> throw IOException(event.message)
                    else -> Unit
                }
            }
        }
        return parse(text.toString(), apps, config, essentials, paused, canPause)
    }

    /**
     * Reads the model's JSON into rows, dropping anything that doesn't hold up:
     * apps that aren't installed, ones already set, and settings N75 refuses.
     */
    fun parse(
        text: String,
        apps: List<AppModel>,
        config: AppConfig,
        essentials: Set<String>,
        paused: Set<String>,
        canPause: Boolean,
    ): List<Change> {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw IOException("AI didn't suggest anything. Try saying it another way.")
        val json = runCatching { JSONObject(text.substring(start, end + 1)) }
            .getOrElse { throw IOException("AI didn't suggest anything. Try saying it another way.") }
        val byPackage = apps.associateBy { it.appPackage }
        fun packages(key: String) = json.optJSONArray(key).strings().distinct().mapNotNull(byPackage::get)

        val free = (Essentials.MAX - essentials.size).coerceAtLeast(0)
        val add = packages("essentials").filter { it.appPackage !in essentials }.take(free).map(::AddEssential)
        val pause = if (canPause) packages("pause").filter { it.appPackage !in paused }.map(::Pause) else emptyList()
        val settings = (0 until (json.optJSONArray("settings")?.length() ?: 0)).mapNotNull { i ->
            val change = json.optJSONArray("settings")?.optJSONObject(i) ?: return@mapNotNull null
            val plan = runCatching { AiSettingsChanges.plan(config, JSONArray().put(change)) }.getOrNull()
            plan?.lines?.singleOrNull()?.let { Setting(change, it) }
        }
        return add + pause + settings
    }

    /** Applies [changes] and returns the receipt line; Undo puts all of it back. */
    suspend fun apply(context: Context, changes: List<Change>): AiReceipt = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val prefs = Prefs(app)
        val store = PausedAppsStore(app)
        val added = JSONArray()
        changes.filterIsInstance<AddEssential>().forEach { (model) ->
            if (Essentials.add(prefs, model)) added.put(JSONObject().put("package", model.appPackage).put("user", model.user.toString()))
        }
        val pausedNow = JSONArray()
        changes.filterIsInstance<Pause>().forEach { (model) ->
            store.pause(model.appPackage)
            pausedNow.put(model.appPackage)
        }
        val settingChanges = changes.filterIsInstance<Setting>()
        var undoSettings = JSONArray()
        if (settingChanges.isNotEmpty()) {
            val plan = AiSettingsChanges.plan(AppConfigStore.live(app), JSONArray().apply { settingChanges.forEach { put(it.change) } })
            AppConfigStore.applyLive(app, AppConfig.fromJson(plan.next))
            undoSettings = plan.undo
        }
        val text = "Set up FTW: ${changes.joinToString("; ") { it.line }}"
        AiReceipts.add(
            app,
            AiSurface.SETUP,
            text,
            AiUndo(UNDO_KIND, JSONObject().put("essentials", added).put("paused", pausedNow).put("changes", undoSettings)),
        )
    }

    /** Registered with [AiReceipts]: takes out what [apply] added. */
    internal suspend fun undo(context: Context, args: JSONObject): Boolean {
        val prefs = Prefs(context)
        val added = args.optJSONArray("essentials")
        for (i in 0 until (added?.length() ?: 0)) {
            val entry = added?.optJSONObject(i) ?: continue
            Essentials.list(prefs)
                .firstOrNull { it.pkg == entry.optString("package") && it.user == entry.optString("user") }
                ?.let { Essentials.remove(prefs, it.slot) }
        }
        val store = PausedAppsStore(context)
        store.packages = store.packages - args.optJSONArray("paused").strings().toSet()
        val settings = args.optJSONArray("changes")
        if (settings != null && settings.length() > 0) {
            val plan = runCatching { AiSettingsChanges.plan(AppConfigStore.live(context), settings) }.getOrNull()
            if (plan != null) AppConfigStore.applyLive(context, AppConfig.fromJson(plan.next))
        }
        return true
    }

    const val UNDO_KIND = "undo_setup"

    private fun JSONArray?.strings(): List<String> =
        (0 until (this?.length() ?: 0)).mapNotNull { this?.optString(it)?.takeIf(String::isNotBlank) }

    /** Packages by foreground time over the last week; empty without usage access. */
    private fun mostUsed(context: Context): List<String> = runCatching {
        val now = System.currentTimeMillis()
        context.getSystemService(UsageStatsManager::class.java)
            .queryAndAggregateUsageStats(now - WEEK_MS, now)
            .values
            .filter { it.totalTimeInForeground > MIN_FOREGROUND_MS }
            .sortedByDescending { it.totalTimeInForeground }
            .take(15)
            .map { "${it.packageName} ${it.totalTimeInForeground / 60_000} min" }
    }.getOrDefault(emptyList())

    private const val TIMEOUT_MS = 60_000L
    private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
    private const val MIN_FOREGROUND_MS = 5L * 60 * 1000
    // "ftw-quick" so the debug demo stream answers it too.
    private const val CACHE_KEY = "ftw-quick-setup"

    private const val INSTRUCTIONS =
        "You help someone set up FTW, a quiet phone launcher. The user message starts with facts as JSON: " +
            "installed apps as \"Label = package\", current Essentials (the few apps on the home screen), how many " +
            "Essentials slots are free, paused apps (opening one makes the person wait first), whether pausing is " +
            "available, the most used apps last week when known, and the FTW settings that may change. Then the " +
            "person says how they use their phone.\n\n" +
            "Suggest a small setup that fits what they said. Output ONLY one JSON object, no prose, no code fences:\n" +
            "{\"essentials\": [package], \"pause\": [package], \"settings\": [{\"path\": \"section.key\", \"value\": \"JSON text\"}]}\n\n" +
            "Rules:\n" +
            "- Use only packages from installedApps, exactly as written.\n" +
            "- essentials: apps they rely on, at most the free slots, none already in Essentials.\n" +
            "- pause: only apps they say they want to use less, and only when canPause is true.\n" +
            "- settings: only paths that exist in settings, with a value of the same kind written as JSON text " +
            "(\"true\", \"3\", \"\\\"dark\\\"\"). Change a setting only when what they said clearly asks for it.\n" +
            "- Fewer good suggestions beat many. Empty lists are fine."
}

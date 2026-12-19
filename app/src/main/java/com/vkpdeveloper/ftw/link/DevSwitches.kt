package com.vkpdeveloper.ftw.link

import android.app.LocaleConfig
import android.app.LocaleManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.DisplayMetrics
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.SettingsHelper
import com.vkpdeveloper.ftw.link.DevSwitchRules.Entry
import com.vkpdeveloper.ftw.link.DevSwitchRules.Step
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Dev Mode's test switches (Settings > Labs > Dev Mode, full build): the phone
 * settings testers flip all day (dark mode, text and display size, an app's
 * language, animations, show taps, pointer location, don't keep activities,
 * layout bounds), set through the debugging lane ([DevShell.command], so
 * [DevShellPolicy] checks each one).
 *
 * These change the whole phone, not just a test app, so before the first
 * change of each CalmOS keeps what it was ([Prefs.devSwitches]), and while
 * anything differs a quiet ongoing notification says so, with Restore. Restore,
 * turning Dev Mode or its lane off, and Forget on the lane put everything back.
 * Restore leaves a setting alone when it no longer reads what CalmOS set (the
 * person changed it by hand since) and says so. The kept list outlives a
 * restart; the notification comes back at boot.
 *
 * `dev.switch {setting, value?, pkg?, restore?, keys?}` is the agents' side
 * (apps/desktop/src/main/mcp/devtools.ts, dev_switch).
 */
object DevSwitches {
    private const val TAG = "DevSwitches"
    const val REQUEST = "dev.switch"
    const val FEATURE = "devSwitches"
    const val RECONNECT = "Reconnect the debugging lane to put these back."
    const val NEEDS_LANE = "Needs the debugging lane (Labs > Dev Mode)."
    const val ACTION_RESTORE = "com.vkpdeveloper.ftw.DEV_SWITCHES_RESTORE"
    private const val CHANNEL = "dev_switches"
    private const val ID = 0x0de8
    private const val COMMAND_MS = 20_000L
    /** The card's read of the on/off switches: short, since it's only for show. */
    private const val READ_MS = 8_000L
    /** The on/off switches, which the card shows as the phone has them until CalmOS changes one. */
    private val ON_OFF = listOf(DevSwitchRules.SHOW_TAPS, DevSwitchRules.POINTER_LOCATION, DevSwitchRules.DONT_KEEP_ACTIVITIES, DevSwitchRules.LAYOUT_BOUNDS)
    private const val BOUNDS_NOTE = "Restart the app to see bounds; apps that are open keep drawing as they were."

    /** Common languages for an app that doesn't list its own (before Android 13's locale_config). */
    val COMMON_LANGUAGES = listOf("en-US", "hi", "ar", "es", "fr", "de", "ja", "pt-BR", "ru", "zh-CN")

    private val lock = Mutex()
    private val changes = MutableStateFlow(0)

    /** Bumped on every change to the kept list, so the card redraws from it. */
    val version: StateFlow<Int> = changes

    private val cardNotes = MutableStateFlow<Map<String, String>>(emptyMap())
    private val working = MutableStateFlow<String?>(null)

    /**
     * The card's last word on each switch, by key (an error or a note), and on Restore under "". Kept here rather
     * than in the card, since a display size change recreates CalmOS's screens while the command runs.
     */
    val notes: StateFlow<Map<String, String>> = cardNotes

    /** The switch the card is changing now, by key. */
    val busy: StateFlow<String?> = working

    /** The card's value for an on/off switch it hasn't changed, so doesn't know: the opposite of what it reads now. */
    const val TOGGLE = "toggle"

    /** The card's change, run apart from the screen so it finishes when a display size change recreates it. */
    fun setFromCard(context: Context, setting: String, value: String, pkg: String? = null) {
        val app = context.applicationContext
        val key = DevSwitchRules.key(setting, pkg)
        working.value = key
        Link.scope.launch {
            val note = try {
                val flip = value == TOGGLE
                set(app, setting, if (flip) "" else value, pkg, flip = flip).optString("note").ifEmpty { null }
            } catch (e: LinkError) {
                e.message
            } catch (e: Exception) {
                e.message ?: "That didn't work."
            }
            // Restore's last word goes once something is changed again.
            cardNotes.update { (it - "").let { notes -> if (note == null) notes - key else notes + (key to note) } }
            working.compareAndSet(key, null)
        }
    }

    /** The card's Restore all. */
    fun restoreFromCard(context: Context) {
        working.value = ""
        restoreLater(context) { done ->
            cardNotes.value = mapOf("" to done.text)
            working.compareAndSet("", null)
        }
    }

    /** The last Restore couldn't reach the lane, so the notification asks to reconnect it. */
    @Volatile private var stuck = false

    private val restoreFailed = MutableStateFlow(false)
    /** The last Restore left switches it couldn't put back (the lane said no to them), so the card offers Forget. */
    val cantRestore: StateFlow<Boolean> = restoreFailed

    fun entries(context: Context): List<Entry> = DevSwitchRules.decode(Prefs(context).devSwitches)

    /** The phone's own density, which the named display sizes are shares of. */
    fun physicalDensity(): Int = DisplayMetrics.DENSITY_DEVICE_STABLE

    private fun save(context: Context, list: List<Entry>) {
        Prefs(context).devSwitches = DevSwitchRules.encode(list)
        if (list.isEmpty()) restoreFailed.value = false
        changes.update { it + 1 }
        refresh(context)
    }

    /** For dev.status: each switch CalmOS changed, with its value before and now. */
    fun status(context: Context): JSONObject = changedJson(entries(context))

    private fun changedJson(list: List<Entry>, now: (Entry) -> String = { it.now }): JSONObject = JSONObject().apply {
        for (e in list) put(e.key, JSONObject().put("before", e.before).put("now", now(e)))
    }

    suspend fun handle(context: Context, m: JSONObject, allowed: () -> Boolean): JSONObject {
        val setting = m.optString("setting").trim()
        val pkg = m.optString("pkg").trim().ifEmpty { null }
        if (m.optBoolean("restore")) {
            val keys = m.optJSONArray("keys")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }.toSet() }
            val only = when {
                keys != null -> keys
                setting.isEmpty() -> null
                setting == DevSwitchRules.APP_LOCALE && pkg == null -> entries(context).filter { it.setting == setting }.map { it.key }.toSet()
                else -> setOf(DevSwitchRules.key(setting, pkg))
            }
            return restore(context, only).json
        }
        return set(context, setting, m.optString("value"), pkg, allowed)
    }

    /**
     * Sets one switch through the lane; keeps its value before the first change. Throws a [LinkError] with a line
     * for the person or agent when it can't.
     */
    suspend fun set(context: Context, setting: String, value: String, pkg: String?, allowed: () -> Boolean = { true }, flip: Boolean = false): JSONObject = lock.withLock {
        val app = context.applicationContext
        if (!BuildConfig.PHONE_SYNC_FULL || !DevMode.enabled(app)) throw LinkError.denied(DevMode.OFF)
        if (setting !in DevSwitchRules.SETTINGS) throw LinkError.failed("There is no test switch called $setting. These are: ${DevSwitchRules.SETTINGS.joinToString(", ")}.")
        if (!DevShell.usable(app)) throw LinkError.denied("$NEEDS_LANE ${DevShell.state(app).second}")
        if (setting == DevSwitchRules.APP_LOCALE) {
            if (pkg == null || !DevShellPolicy.isPackage(pkg)) throw LinkError.failed("App language needs the test app's package.")
            // Only ever a test app's language, never the person's own apps.
            if (pkg !in Prefs(app).devApps) throw LinkError.denied("$pkg isn't one of Dev Mode's test apps.")
            if (!DevMode.isInstalled(app, pkg)) throw LinkError.failed("$pkg isn't installed.")
        }
        fun targetFor(v: String): String = try {
            DevSwitchRules.target(setting, v, Build.VERSION.SDK_INT, physicalDensity())
        } catch (e: IllegalArgumentException) {
            throw LinkError.failed(e.message ?: "That value isn't one this switch takes.")
        }
        // Checked before anything is read; a flip is worked out from what it reads.
        val asked = if (flip) null else targetFor(value)
        val key = DevSwitchRules.key(setting, pkg)
        val shell: suspend (List<String>) -> JSONObject = { argv -> DevShell.command(app, argv, COMMAND_MS, allowed) }
        val list = entries(app)
        val kept = list.firstOrNull { it.key == key }
        val current = read(app, key, shell)
        val unread = "Couldn't read ${name(setting)} first, so it wasn't changed."
        val before = kept?.before ?: current ?: if (setting == DevSwitchRules.APP_LOCALE) "" else throw LinkError.failed(unread)
        if (!DevSwitchRules.canRestore(setting, before)) {
            throw LinkError.failed("Dark mode follows the phone's own schedule, which CalmOS couldn't put back, so it's left as it is. Change it in Android's Settings if you need to.")
        }
        val target = asked ?: targetFor(DevSwitchRules.flipped(current ?: throw LinkError.failed(unread)))
        val next = DevSwitchRules.record(list, key, before, target)
        // Kept before the change goes, so Restore still knows it if CalmOS stops halfway. Going back to how it was,
        // the switch stays listed until that has gone.
        val back = next.none { it.key == key }
        if (!back) save(app, next)
        val failed = putValue(key, target, shell)
        if (failed != null) {
            // Whatever it reads now is what is kept; unread, the change stays listed so Restore puts it back.
            val after = runCatching { read(app, key, shell) }.getOrNull()
            if (after != null) save(app, DevSwitchRules.record(list, key, before, after))
            throw LinkError.failed(failed)
        }
        // The lane worked, so an earlier Restore's "reconnect" no longer holds.
        stuck = false
        if (back) save(app, next) else refresh(app)
        val out = JSONObject().put("changed", JSONObject().put(key, JSONObject().put("before", before).put("now", target)))
        if (setting == DevSwitchRules.LAYOUT_BOUNDS) out.put("note", BOUNDS_NOTE)
        out
    }

    /** What Restore came to. */
    class Restored(val putBack: List<Entry>, val leftAlone: List<String>, val failed: List<String>, val laneGone: Boolean, val text: String) {
        val json: JSONObject
            get() = JSONObject()
                .put("changed", changedJson(putBack) { it.before })
                .put("left", JSONArray(leftAlone))
                .put("failed", JSONArray(failed))
                .put("laneGone", laneGone)
                .put("text", text)
    }

    /**
     * Puts back every switch CalmOS changed, or those in [only] (by key), newest first, leaving one the person changed
     * by hand since. Without the lane the list and the notification stay, asking to reconnect it.
     */
    suspend fun restore(context: Context, only: Set<String>? = null): Restored = lock.withLock {
        val app = context.applicationContext
        val list = entries(app)
        val targets = list.filter { only == null || it.key in only }
        if (targets.isEmpty()) return@withLock Restored(emptyList(), emptyList(), emptyList(), false, DevSwitchRules.restoreText(emptyList(), emptyList(), emptyList()))
        // An app whose language CalmOS changed may have left the test apps since; putting it back is still allowed.
        val ours = list.mapNotNull { it.pkg }.toSet()
        val shell: suspend (List<String>) -> JSONObject = { argv -> DevShell.restoring(app, argv, COMMAND_MS, ours) }
        val physical = physicalDensity()
        val label = { e: Entry -> labelOf(app, e, physical) }
        val remaining = list.toMutableList()
        val putBack = mutableListOf<Entry>()
        val leftAlone = mutableListOf<String>()
        val failed = mutableListOf<String>()
        var laneGone = !DevShell.paired(app)
        if (!laneGone) {
            try {
                // A command the shell policy refuses fails only its own switch; a lane that's gone stops them all.
                val refused = HashMap<String, String>()
                suspend fun <T> orRefused(e: Entry, block: suspend () -> T): T? = try {
                    block()
                } catch (err: LinkError) {
                    if (DevSwitchRules.laneLost(err.code)) throw err
                    refused[e.key] = err.message ?: "the phone said no"
                    null
                }
                // Newest change first, each read just before its write, so one the person changes meanwhile is left as they set it.
                for (e in targets.asReversed()) {
                    // An app that was uninstalled took its language with it.
                    val now = if (e.pkg != null && !DevMode.isInstalled(app, e.pkg!!)) e.before else orRefused(e) { read(app, e.key, shell) }
                    val refusedWhy = refused[e.key]
                    if (refusedWhy != null) {
                        failed += "${label(e)} ($refusedWhy)"
                        continue
                    }
                    when (DevSwitchRules.plan(listOf(e)) { now }.single()) {
                        is Step.AlreadyBack -> remaining.remove(e)
                        is Step.LeftAlone -> {
                            remaining.remove(e)
                            leftAlone += label(e)
                        }
                        is Step.PutBack -> {
                            val why = orRefused(e) { putValue(e.key, e.before, shell) } ?: refused[e.key]
                            if (why == null) {
                                remaining.remove(e)
                                putBack += e
                            } else {
                                failed += "${label(e)} ($why)"
                            }
                        }
                    }
                }
            } catch (e: LinkError) {
                laneGone = true
            }
        }
        stuck = laneGone
        restoreFailed.value = failed.isNotEmpty() && remaining.isNotEmpty()
        save(app, remaining)
        val text = when {
            !laneGone -> DevSwitchRules.restoreText(putBack.map(label), leftAlone, failed)
            putBack.isEmpty() && leftAlone.isEmpty() && failed.isEmpty() -> RECONNECT
            else -> "${DevSwitchRules.restoreText(putBack.map(label), leftAlone, failed)} $RECONNECT"
        }
        Restored(putBack, leftAlone, failed, laneGone, text)
    }

    /** Restore in the background, for the notification's button and for Dev Mode or the lane going off. */
    fun restoreLater(context: Context, then: (Restored) -> Unit = {}) {
        val app = context.applicationContext
        Link.scope.launch {
            val done = try {
                restore(app)
            } catch (e: Exception) {
                Log.w(TAG, "Restore failed", e)
                Restored(emptyList(), emptyList(), emptyList(), false, "Couldn't put them back: ${e.message ?: "something went wrong"}.")
            }
            then(done)
        }
    }

    /** Forget on the lane: what CalmOS changed is put back first, while the lane can still do it; then [forget] runs on the main thread. */
    fun restoreThenForget(context: Context, forget: () -> Unit) {
        if (entries(context).isEmpty()) return forget()
        restoreLater(context) { Handler(Looper.getMainLooper()).post(forget) }
    }

    /** Dev Mode or its lane was switched: off with switches changed puts them back. */
    fun settingChanged(context: Context) {
        val app = context.applicationContext
        if (!BuildConfig.PHONE_SYNC_FULL) return
        if (!DevShell.enabled(app) && entries(app).isNotEmpty()) restoreLater(app) else refresh(app)
    }

    /**
     * At boot: the notification comes back while anything is still changed. Layout bounds is a property Android
     * clears at restart, so it is no longer listed.
     */
    fun onBoot(context: Context) {
        if (!BuildConfig.PHONE_SYNC_FULL) return
        val app = context.applicationContext
        val list = entries(app)
        if (list.isEmpty()) return
        val left = list.filter { it.setting != DevSwitchRules.LAYOUT_BOUNDS }
        if (left.size != list.size) save(app, left) else refresh(app)
    }

    /**
     * Stops listing the switches without changing them, for a lane that can't come back; the settings stay as they
     * are. Waits for a change or Restore that is running, so it can't drop what that one keeps or put back what it took.
     */
    fun forgetList(context: Context) {
        val app = context.applicationContext
        Link.scope.launch {
            lock.withLock {
                stuck = false
                restoreFailed.value = false
                save(app, emptyList())
            }
        }
    }

    /**
     * The on/off switches as the phone has them now, read through the lane so the card can show the phone's own
     * value for one CalmOS hasn't changed. One that can't be read is left out; the first failure ends the reading,
     * so a lane that's out of reach costs one wait, not four. Not under [lock], so a change isn't held up by it.
     */
    suspend fun readToggles(context: Context): Map<String, String> {
        val app = context.applicationContext
        if (!BuildConfig.PHONE_SYNC_FULL || !DevMode.enabled(app) || !DevShell.usable(app)) return emptyMap()
        val shell: suspend (List<String>) -> JSONObject = { argv -> DevShell.command(app, argv, READ_MS) }
        val out = mutableMapOf<String, String>()
        for (setting in ON_OFF) {
            val value: String? = try {
                read(app, setting, shell)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            out[setting] = value ?: break
        }
        return out
    }

    /** The current value of [key], or null when it can't be read. */
    private suspend fun read(context: Context, key: String, shell: suspend (List<String>) -> JSONObject): String? {
        val setting = DevSwitchRules.settingOf(key)
        if (setting == DevSwitchRules.APP_LOCALE) {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) appLocales(context, DevSwitchRules.pkgOf(key).orEmpty()) else null
        }
        val outputs = DevSwitchRules.reads(setting).map { argv ->
            val out = shell(argv)
            if (out.opt("code").let { it is Int && it != 0 }) return null
            out.optString("out")
        }
        return DevSwitchRules.parse(setting, outputs)
    }

    /** Runs [key]'s commands for [value]; null when they all went, else what the shell said. */
    private suspend fun putValue(key: String, value: String, shell: suspend (List<String>) -> JSONObject): String? {
        for (argv in DevSwitchRules.sets(key, value)) {
            val out = shell(argv)
            val code = out.opt("code")
            val text = out.optString("out").trim()
            // Some commands print an error and still exit 0.
            if ((code is Int && code != 0) || text.startsWith("Error", ignoreCase = true) || text.startsWith("Exception") || text.contains("Unknown command")) {
                return text.lineSequence().firstOrNull { it.isNotBlank() }?.take(200) ?: "the phone said no (exit $code)"
            }
        }
        return null
    }

    /** The app's chosen languages ("" for the phone's own); null when Android doesn't say (CalmOS didn't install it). */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun appLocales(context: Context, pkg: String): String? = runCatching {
        context.getSystemService(LocaleManager::class.java)?.getApplicationLocales(pkg)?.toLanguageTags()
    }.getOrNull()

    /** The languages [pkg] says it has (Android 13+), or a short common list. */
    fun languagesOf(context: Context, pkg: String): List<String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            declaredLanguages(context, pkg)?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return COMMON_LANGUAGES
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun declaredLanguages(context: Context, pkg: String): List<String>? = runCatching {
        val appContext = context.createPackageContext(pkg, 0)
        val config = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) LocaleConfig.fromContextIgnoringOverride(appContext) else LocaleConfig(appContext)
        if (config.status != LocaleConfig.STATUS_SUCCESS) return@runCatching null
        config.supportedLocales?.toLanguageTags()?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
    }.getOrNull()

    /** "Hindi" for "hi", in the phone's language. */
    fun languageName(tags: String): String {
        val first = tags.substringBefore(',').trim()
        if (first.isEmpty()) return "Phone's language"
        return Locale.forLanguageTag(first).getDisplayName(Locale.getDefault()).ifBlank { first }
    }

    fun labelOf(context: Context, entry: Entry, physical: Int = physicalDensity()): String =
        DevSwitchRules.label(entry, physical, appName = { DevMode.labelOf(context, it) }, language = ::languageName)

    private fun name(setting: String): String = when (setting) {
        DevSwitchRules.DARK -> "dark mode"
        DevSwitchRules.FONT_SCALE -> "text size"
        DevSwitchRules.DENSITY -> "display size"
        DevSwitchRules.ANIMATIONS -> "the animation scales"
        DevSwitchRules.SHOW_TAPS -> "show taps"
        DevSwitchRules.POINTER_LOCATION -> "pointer location"
        DevSwitchRules.DONT_KEEP_ACTIVITIES -> "don't keep activities"
        DevSwitchRules.LAYOUT_BOUNDS -> "layout bounds"
        else -> setting
    }

    /** Shows the notification while anything differs, or takes it away. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        val list = entries(app)
        if (list.isEmpty() || !BuildConfig.PHONE_SYNC_FULL) {
            stuck = false
            runCatching { nm.cancel(ID) }
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Test switches", NotificationManager.IMPORTANCE_LOW))
        }
        val physical = physicalDensity()
        val title = DevSwitchRules.summary(list.map { labelOf(app, it, physical) })
        val body = if (stuck || !DevShell.paired(app)) RECONNECT else "The whole phone is changed, not just the test app. Restore puts everything back."
        val restore = PendingIntent.getBroadcast(
            app, ID,
            Intent(app, DevSwitchesReceiver::class.java).setAction(ACTION_RESTORE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            app, ID,
            Intent(app, MainActivity::class.java)
                .setAction(SettingsHelper.ACTION_OPEN_FTW_SETTINGS)
                .putExtra(SettingsHelper.EXTRA_PANE, "LABS")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(R.drawable.ic_computer_tile, "Restore", restore)
            .addAction(R.drawable.ic_computer_tile, "Open", open)
            .build()
        runCatching { nm.notify(ID, notification) }
    }
}

/** The test switches notification's Restore button. */
class DevSwitchesReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DevSwitches.ACTION_RESTORE) return
        DevSwitches.restoreLater(context)
    }
}

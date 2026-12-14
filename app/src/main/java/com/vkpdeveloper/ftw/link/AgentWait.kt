package com.vkpdeveloper.ftw.link

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.BuildConfig
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * `agent.wait` (full build): an agent waits, on the phone, until something it
 * needs is true, so a task carries on after a step that was the person's
 * (tapping Install, typing a PIN) without the agent reading the screen over
 * and over. The phone checks locally a few times a second and answers once:
 * `{met, waited, what}`. One request waits at most [MAX_MS]; the computer asks
 * again while the agent's own wait lasts.
 *
 * What it waits for (`until`):
 * - `person`: the step last handed to the person ([handedOff]) is done. An
 *   install or removal once Android says an app was added, updated or
 *   removed; any other step once the person left its screen (another app in
 *   front, or the words that asked them gone).
 * - `installed` / `removed`: an app, by package or by name; with neither, any app.
 * - `open`: an app in front, by package or name.
 * - `text` / `gone`: words on the screen, or no longer on it. Never read
 *   inside payment and banking apps or apps behind App lock.
 * - `unlocked`: the screen on and the phone unlocked.
 */
object AgentWait {
    const val REQUEST = "agent.wait"
    const val FEATURE = "agentWait"
    const val MAX_MS = 25_000L
    private const val STEP_MS = 300L
    /** Apps are listed at most this often while a wait watches for one to come or go. */
    private const val APPS_EVERY_MS = 1_000L
    /** Another app in front this long counts as the person having left the step. */
    private const val AWAY_MS = 1_200L
    private const val NOTHING_HANDED = "Nothing was handed to the person"

    /** The step last handed to the person, and for an install what Android said since. */
    class HandOff(val step: AgentRules.Step, val pkg: String, val label: String?, val at: Long) {
        @Volatile var changed: String? = null
    }

    @Volatile var handOff: HandOff? = null
        private set
    private var receiver: BroadcastReceiver? = null

    /** Called as a step goes to the person. An install listens for the app Android adds, updates or removes. */
    @Synchronized
    fun handedOff(context: Context, step: AgentRules.Step, pkg: String, label: String?) {
        val given = HandOff(step, pkg, label?.trim()?.takeIf { it.isNotEmpty() }, SystemClock.uptimeMillis())
        handOff = given
        val app = context.applicationContext
        stopListening(app)
        if (step != AgentRules.Step.INSTALL) return
        val listener = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val changed = intent.data?.schemeSpecificPart ?: return
                // An update sends removed then added; the added one wins.
                if (intent.action == Intent.ACTION_PACKAGE_REMOVED && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
                given.changed = if (intent.action == Intent.ACTION_PACKAGE_REMOVED) "removed $changed" else "installed ${appName(c, changed)}"
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        runCatching { ContextCompat.registerReceiver(app, listener, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
            .onSuccess { receiver = listener }
    }

    @Synchronized
    private fun stopListening(app: Context) {
        receiver?.let { runCatching { app.unregisterReceiver(it) } }
        receiver = null
    }

    suspend fun wait(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        if (!BuildConfig.PHONE_SYNC_FULL) throw LinkError.unsupported("Agents need the full build of CalmOS")
        if (!LinkAgent.hasSession(connection, m.optString("agent"))) throw LinkError.failed(LinkAgent.NO_SESSION)
        val app = context.applicationContext
        val until = m.optString("until")
        val pkg = m.optString("pkg").trim().ifBlank { null }
        val name = m.optString("name").trim().ifBlank { null }
        val text = m.optString("text").trim().ifBlank { null }
        val ms = m.optLong("ms", MAX_MS).coerceIn(STEP_MS, MAX_MS)
        val needsScreen = until in setOf("open", "text", "gone") || (until == "person" && handOff?.step != AgentRules.Step.INSTALL)
        if (needsScreen && (!LinkControl.available(app) || PhoneControlService.running == null)) throw LinkError.denied(LinkAgent.CONTROL_OFF)
        val state = State()
        val check: Check = when (until) {
            "person" -> personCheck(app) ?: return answer(true, 0, NOTHING_HANDED)
            "installed", "removed" -> appsCheck(app, pkg, name, want = until == "installed")
            "open" -> {
                if (pkg == null && name == null) throw LinkError.failed("Say which app: pkg or name")
                Check { s -> s.front(app)?.takeIf { it == pkg || (name != null && labelMatches(app, it, name)) }?.let { "${appName(app, it)} is open" } }
            }
            "text", "gone" -> {
                val words = text ?: throw LinkError.failed("Say which text")
                val want = until == "text"
                Check { s -> if (s.hasText(app, words) == want) (if (want) "on screen" else "gone") else null }
            }
            "unlocked" -> Check { _ -> if (awake(app)) "unlocked" else null }
            else -> throw LinkError.failed("Wait for person, installed, removed, open, text, gone or unlocked")
        }
        val start = SystemClock.uptimeMillis()
        while (true) {
            val met = check.met(state)
            val waited = SystemClock.uptimeMillis() - start
            if (met != null) {
                if (until == "person") handOff = null
                return answer(true, waited, met)
            }
            if (connection.closed || waited + STEP_MS > ms) return answer(false, waited, null)
            delay(STEP_MS)
        }
    }

    private fun answer(met: Boolean, waited: Long, what: String?): JSONObject =
        JSONObject().put("met", met).put("waited", waited).apply { if (what != null) put("what", what) }

    // ---- checks -------------------------------------------------------------------

    private fun interface Check {
        /** What made it true, or null while it isn't yet. */
        fun met(state: State): String?
    }

    /** What one wait keeps between its checks. */
    private class State {
        var awaySince = 0L
        var appsAt = 0L
        var apps: Set<String>? = null

        fun front(context: Context): String? {
            if (!awake(context)) return null
            return PhoneControlService.running?.let { AgentScreen.foreground(it) }
        }

        /** Whether the words are on screen; null when it can't be read (locked, off-limits app, no service). */
        fun hasText(context: Context, words: String): Boolean? {
            if (!awake(context)) return null
            val service = PhoneControlService.running ?: return null
            val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return null
            return try {
                val pkg = root.packageName?.toString().orEmpty()
                if (offLimits(context, pkg)) return null
                val found = root.findAccessibilityNodeInfosByText(words).orEmpty()
                val shown = found.any { it.isVisibleToUser }
                found.forEach { it.release() }
                shown
            } finally {
                root.release()
            }
        }

        /** The phone's apps, listed at most every [APPS_EVERY_MS]. */
        fun apps(context: Context): Set<String> {
            val now = SystemClock.uptimeMillis()
            apps?.let { if (now - appsAt < APPS_EVERY_MS) return it }
            return packages(context).also {
                apps = it
                appsAt = now
            }
        }
    }

    private fun personCheck(context: Context): Check? {
        val given = handOff ?: return null
        if (given.step == AgentRules.Step.INSTALL) return Check { _ -> given.changed }
        return Check { s ->
            val front = s.front(context) ?: return@Check null
            val now = SystemClock.uptimeMillis()
            if (front != given.pkg) {
                if (s.awaySince == 0L) s.awaySince = now
                return@Check if (now - s.awaySince >= AWAY_MS) "the person left that screen" else null
            }
            s.awaySince = 0L
            val label = given.label ?: return@Check null
            if (s.hasText(context, label) == false) "the step's screen is gone" else null
        }
    }

    private fun appsCheck(context: Context, pkg: String?, name: String?, want: Boolean): Check {
        var seen: Set<String>? = null
        var found: String? = null
        fun find(apps: Set<String>): String? {
            if (apps !== seen) {
                seen = apps
                found = if (pkg != null) pkg.takeIf { it in apps } else apps.firstOrNull { labelMatches(context, it, name!!) }
            }
            return found
        }
        if (pkg != null || name != null) {
            return Check { s ->
                val hit = find(s.apps(context))
                when {
                    want && hit != null -> "installed ${appName(context, hit)}"
                    !want && hit == null -> "removed ${pkg ?: name}"
                    else -> null
                }
            }
        }
        val before = packages(context)
        return Check { s ->
            val now = s.apps(context)
            if (want) (now - before).firstOrNull()?.let { "installed ${appName(context, it)}" } else (before - now).firstOrNull()?.let { "removed $it" }
        }
    }

    // ---- the phone ------------------------------------------------------------------

    private fun awake(context: Context): Boolean {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        return (power?.isInteractive ?: true) && !(keyguard?.isKeyguardLocked ?: false)
    }

    private fun offLimits(context: Context, pkg: String): Boolean =
        runCatching { AgentScreen.ensureAllowedApp(context, pkg) }.isFailure

    /** Apps a person can open, by package. */
    internal fun packages(context: Context): Set<String> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return runCatching {
            context.packageManager.queryIntentActivities(launcher, 0).mapTo(HashSet()) { it.activityInfo.packageName }
        }.getOrDefault(emptySet())
    }

    private fun label(context: Context, pkg: String): String? = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()

    internal fun appName(context: Context, pkg: String): String {
        val label = label(context, pkg)
        return if (label.isNullOrBlank() || label == pkg) pkg else "$label ($pkg)"
    }

    internal fun labelMatches(context: Context, pkg: String, name: String): Boolean {
        val label = label(context, pkg) ?: return false
        return label.equals(name, ignoreCase = true) || label.contains(name, ignoreCase = true)
    }
}

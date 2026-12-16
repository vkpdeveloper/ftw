package com.vkpdeveloper.ftw.link

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.BuildConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.text.Normalizer

/**
 * `agent.wait` (full build): an agent waits, on the phone, until something it
 * needs is true, so a task carries on after a step that was the person's
 * (tapping Install, typing a PIN) without the agent reading the screen over
 * and over. The phone checks locally when something may have changed (a
 * screen event from the accessibility service, an app added or removed, the
 * phone unlocked, Done or Cancel), at most every [STEP_MS], and otherwise
 * only every [SAFETY_MS], and answers once: `{met, waited, why, what}`. One
 * request waits at most [MAX_MS]; the computer asks again while the agent's
 * own wait lasts.
 *
 * What it waits for (`until`):
 * - `person`: the step last handed to the person ([handedOff], or an agent's
 *   own `agent.handoff`) has ended. The answer's `why` says how: `done` (the
 *   person tapped Done, or Android installed or removed the app), `cancelled`
 *   (they tapped Cancel), or `changed` (the dialog closed, or the screen the
 *   step was on moved on). Leaving the app never ends a step in it ([AgentHandOff]).
 * - `installed` / `removed`: an app, by package or by name; with neither, any app.
 * - `open`: an app in front, by package or name.
 * - `text` / `gone`: words on the screen, or no longer on it. Never read
 *   inside payment and banking apps or apps behind App lock.
 * - `unlocked`: the screen on and the phone unlocked.
 */
object AgentWait {
    const val REQUEST = "agent.wait"
    const val FEATURE = "agentWait"
    const val HANDOFF = "agent.handoff"
    const val HANDOFF_FEATURE = "agentHandoff"
    const val MAX_MS = 25_000L
    /** Checks come at most this often, however busy the screen. */
    private const val STEP_MS = 300L
    /** With nothing changing, a wait still checks this often, in case an event was missed. */
    internal const val SAFETY_MS = 2_000L
    /** Apps are listed again after Android says one came or went, or at most this long after the last list. */
    private const val APPS_SAFETY_MS = 10_000L
    private const val NOTHING_HANDED = "Nothing was handed to the person"
    private const val MAX_REASON = 160
    /** Words and fields read from a screen at most. */
    private const val MAX_NODES = 600
    private const val MAX_WORD = 80
    private const val NOTIFY_OFF = "Turn on CalmOS notifications on the phone first. Agents show there, and you stop them there."

    @Volatile var handOff: AgentHandOff.Given? = null
        private set
    private var receiver: BroadcastReceiver? = null
    private var nextId = 1

    /** Bumped by anything that may have changed what a wait checks; waits sleep until it moves. */
    private val pulse = MutableStateFlow(0L)
    /** Bumped when Android adds, updates or removes an app, so the app list is read again. */
    @Volatile private var appsChanged = 0L
    /** Waits running now; screen events are passed on only while there is one. */
    @Volatile private var waiting = 0

    /** Something on the screen changed (from the accessibility service): running waits check again. */
    fun screenChanged() {
        if (waiting > 0) poke()
    }

    private fun poke() {
        pulse.update { it + 1 }
    }

    /**
     * Records a step going to the person, before its notification shows
     * (whose Done and Cancel carry the returned id). Notes the screen as it is,
     * to tell later when it has moved on; an install listens for the app
     * Android adds, updates or removes.
     */
    @Synchronized
    fun handedOff(context: Context, kind: AgentHandOff.Kind, pkg: String, label: String?, field: AgentHandOff.Field? = null): AgentHandOff.Given {
        val app = context.applicationContext
        val look = if (kind == AgentHandOff.Kind.INSTALL) null else look(app)
        val onScreen = look?.takeIf { it.pkg == pkg }
        // An agent's hand-off is on the field in focus, or the screen's only one.
        val anchor = field ?: if (kind == AgentHandOff.Kind.AGENT && label == null) focusedField() ?: onScreen?.fields?.singleOrNull() else null
        val given = AgentHandOff.Given(
            id = nextId++,
            kind = kind,
            pkg = pkg,
            label = label?.trim()?.takeIf { it.isNotEmpty() },
            field = anchor,
            words = onScreen?.words.orEmpty(),
            dialog = pkg in AgentRules.PERSON_APPS,
        )
        handOff = given
        stopListening(app)
        if (kind != AgentHandOff.Kind.INSTALL) return given
        val listener = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val changed = intent.data?.schemeSpecificPart ?: return
                // An update sends removed then added; the added one wins.
                if (intent.action == Intent.ACTION_PACKAGE_REMOVED && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
                given.installed = if (intent.action == Intent.ACTION_PACKAGE_REMOVED) "removed $changed" else "installed ${appName(c, changed)}"
                poke()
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
        return given
    }

    /** Done or Cancel on hand-off [id]'s notification. */
    fun answer(id: Int, done: Boolean) {
        handOff?.takeIf { it.id == id }?.answer = if (done) "done" else "cancelled"
        poke()
    }

    @Synchronized
    private fun stopListening(app: Context) {
        receiver?.let { runCatching { app.unregisterReceiver(it) } }
        receiver = null
    }

    /**
     * `agent.handoff`: an agent hands the person a step it decides is theirs,
     * such as typing a code sent by text, with a short reason. The phone shows
     * it with Done and Cancel; `agent.wait` with `person` then waits for it.
     */
    fun handOffFromAgent(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        if (!BuildConfig.PHONE_SYNC_FULL) throw LinkError.unsupported("Agents need the full build of CalmOS")
        val agent = AgentRules.name(m.optString("agent"))
        if (!LinkAgent.hasSession(connection, agent)) throw LinkError.failed(LinkAgent.NO_SESSION)
        val app = context.applicationContext
        if (!AgentNotices.canNotify(app)) throw LinkError.denied(NOTIFY_OFF)
        val reason = AgentRules.clean(m.optString("reason"), MAX_REASON) ?: throw LinkError.failed("Say what the person should do")
        val until = AgentRules.clean(m.optString("until_gone"), MAX_REASON)
        val front = PhoneControlService.running?.takeIf { awake(app) }?.let { AgentScreen.foreground(it) }.orEmpty()
        val given = handedOff(app, AgentHandOff.Kind.AGENT, front, until)
        AgentNotices.handOff(app, front, AgentRules.stepTitle(agent), AgentRules.agentStepText(reason), given.id)
        return JSONObject().put("id", given.id).put("anchor", anchorOf(given))
    }

    /** What will show the step is over, besides Done: "field", "words", "screen" or "done" (only the button). */
    private fun anchorOf(given: AgentHandOff.Given): String = when {
        given.field != null -> "field"
        given.label != null -> "words"
        given.words.size >= 3 -> "screen"
        else -> "done"
    }

    suspend fun wait(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        if (!BuildConfig.PHONE_SYNC_FULL) throw LinkError.unsupported("Agents need the full build of CalmOS")
        val agent = m.optString("agent")
        if (!LinkAgent.hasSession(connection, agent)) throw LinkError.failed(LinkAgent.NO_SESSION)
        val app = context.applicationContext
        AgentActivity.did(app, connection.fingerprint, AgentRules.name(m.optString("agent")), AgentActivityRules.Doing.WAITING)
        val until = m.optString("until")
        val pkg = m.optString("pkg").trim().ifBlank { null }
        val name = m.optString("name").trim().ifBlank { null }
        val text = m.optString("text").trim().ifBlank { null }
        val ms = m.optLong("ms", MAX_MS).coerceIn(STEP_MS, MAX_MS)
        val needsScreen = until in setOf("open", "text", "gone")
        if (needsScreen && (!LinkControl.available(app) || PhoneControlService.running == null)) throw LinkError.denied(LinkAgent.CONTROL_OFF)
        val state = State()
        val check: Check = when (until) {
            "person" -> return person(app, connection, agent, ms)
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
        val watch = Watch(app)
        try {
            val start = SystemClock.uptimeMillis()
            while (true) {
                val seen = pulse.value
                // Stop on the phone ends the session: the wait ends with it rather than going on watching.
                if (!LinkAgent.hasSession(connection, agent)) throw LinkError.failed(LinkAgent.NO_SESSION)
                val met = check.met(state)
                val waited = SystemClock.uptimeMillis() - start
                if (met != null) return answer(true, waited, met)
                if (connection.closed || waited + STEP_MS > ms) return answer(false, waited, null)
                nap(seen, start, ms, settling = false)
            }
        } finally {
            watch.stop()
        }
    }

    /**
     * Sleeps [STEP_MS], then on until something changes ([pulse] moves past
     * [seen]) or [SAFETY_MS] since the last check, never past the wait's end
     * ([start] + [ms]). While a hand-off's end is [settling] (it has to hold
     * a moment), it checks again after [STEP_MS] as before.
     */
    private suspend fun nap(seen: Long, start: Long, ms: Long, settling: Boolean) {
        delay(STEP_MS)
        if (settling) return
        val left = ms - (SystemClock.uptimeMillis() - start) - STEP_MS
        val cap = minOf(SAFETY_MS - STEP_MS, left)
        if (cap > 0) withTimeoutOrNull(cap) { pulse.first { it != seen } }
    }

    /**
     * What tells one running wait of changes besides screen events (which
     * come from the accessibility service, [screenChanged]): unlocking, the
     * screen going on or off, and apps being added or removed. [stop] once
     * the wait answers.
     */
    private class Watch(private val app: Context) {
        private val screen = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = poke()
        }
        private val apps = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                appsChanged++
                poke()
            }
        }
        private val screenOn: Boolean
        private val appsOn: Boolean

        init {
            val screenFilter = IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            val appsFilter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addDataScheme("package")
            }
            screenOn = runCatching { ContextCompat.registerReceiver(app, screen, screenFilter, ContextCompat.RECEIVER_NOT_EXPORTED) }.isSuccess
            appsOn = runCatching { ContextCompat.registerReceiver(app, apps, appsFilter, ContextCompat.RECEIVER_NOT_EXPORTED) }.isSuccess
            synchronized(AgentWait) { waiting++ }
        }

        fun stop() {
            synchronized(AgentWait) { waiting-- }
            if (screenOn) runCatching { app.unregisterReceiver(screen) }
            if (appsOn) runCatching { app.unregisterReceiver(apps) }
        }
    }

    private fun answer(met: Boolean, waited: Long, what: String?, why: String = "done"): JSONObject =
        JSONObject().put("met", met).put("waited", waited).apply {
            if (met) put("why", why)
            if (what != null) put("what", what)
        }

    /** Waits for the step last handed to the person; done, cancelled or changed ends it, and takes its notification away. */
    private suspend fun person(app: Context, connection: LinkConnection, agent: String, ms: Long): JSONObject {
        val given = handOff ?: return answer(true, 0, NOTHING_HANDED)
        val watch = Watch(app)
        try {
            val start = SystemClock.uptimeMillis()
            while (true) {
                val seen = pulse.value
                if (!LinkAgent.hasSession(connection, agent)) throw LinkError.failed(LinkAgent.NO_SESSION)
                val now = SystemClock.uptimeMillis()
                val front = if (given.kind == AgentHandOff.Kind.INSTALL && !given.dialog) null else frontApp(app)
                val look = if (front == given.pkg && !given.dialog) look(app) else null
                AgentHandOff.judge(given, front, look, now)?.let { end ->
                    synchronized(this) { if (handOff === given) handOff = null }
                    AgentNotices.cancelStep(app)
                    return answer(true, now - start, end.what, end.why)
                }
                if (connection.closed || now - start + STEP_MS > ms) return answer(false, now - start, null)
                nap(seen, start, ms, settling = AgentHandOff.settling(given))
            }
        } finally {
            watch.stop()
        }
    }

    private fun frontApp(context: Context): String? {
        if (!awake(context)) return null
        return PhoneControlService.running?.let { AgentScreen.foreground(it) }
    }

    /** The screen now, or null when it can't be read (locked, no service, an app that stays off-limits). */
    internal fun look(context: Context): AgentHandOff.Look? {
        if (!awake(context)) return null
        val service = PhoneControlService.running ?: return null
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return null
        try {
            val pkg = root.packageName?.toString().orEmpty()
            if (offLimits(context, pkg)) return null
            val words = HashSet<String>()
            val fields = ArrayList<AgentHandOff.Field>()
            var seen = 0
            fun walk(node: AccessibilityNodeInfo) {
                if (seen++ > MAX_NODES) return
                if (node.isVisibleToUser) {
                    if (node.isEditable) {
                        fields += AgentHandOff.Field.of(node)
                    } else {
                        listOfNotNull(node.text, node.contentDescription).forEach { t ->
                            val word = t.toString().trim()
                            if (word.isNotEmpty()) words += word.take(MAX_WORD)
                        }
                    }
                }
                for (i in 0 until node.childCount) {
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    walk(child)
                    child.release()
                }
            }
            walk(root)
            return AgentHandOff.Look(pkg, words, fields)
        } finally {
            root.release()
        }
    }

    private fun focusedField(): AgentHandOff.Field? {
        val service = PhoneControlService.running ?: return null
        val node = runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return null
        return try {
            if (node.isEditable && !offLimits(service, node.packageName?.toString().orEmpty())) AgentHandOff.Field.of(node) else null
        } finally {
            node.release()
        }
    }

    // ---- checks -------------------------------------------------------------------

    private fun interface Check {
        /** What made it true, or null while it isn't yet. */
        fun met(state: State): String?
    }

    /** What one wait keeps between its checks. */
    private class State {
        var appsAt = 0L
        var appsSeen = -1L
        var apps: Set<String>? = null

        fun front(context: Context): String? {
            if (!awake(context)) return null
            return PhoneControlService.running?.let { AgentScreen.foreground(it) }
        }

        /**
         * Whether the words are on screen, matched as the computer's wait_for
         * matches them (text, description, hint or id, case and accents
         * ignored), in the windows a read of the screen covers (another app
         * beside the one in front, unless it is off-limits itself); null when
         * it can't be read (locked, off-limits app in front, no service).
         */
        fun hasText(context: Context, words: String): Boolean? {
            if (!awake(context)) return null
            val service = PhoneControlService.running ?: return null
            val (w, h) = service.screenSize()
            val picked = runCatching { AgentScreen.pickRoots(context, service, w, h) }.getOrNull() ?: return null
            return try {
                val want = WaitWords.fold(words.trim())
                if (want.isEmpty()) return false
                var seen = 0
                fun walk(node: AccessibilityNodeInfo): Boolean {
                    if (seen++ > MAX_NODES) return false
                    if (node.isVisibleToUser) {
                        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText else null
                        if (WaitWords.holds(listOf(node.text, node.contentDescription, hint, AgentTree.shortId(node.viewIdResourceName)), want)) return true
                    }
                    for (i in 0 until node.childCount) {
                        val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                        val found = try { walk(child) } finally { child.release() }
                        if (found) return true
                    }
                    return false
                }
                picked.roots.any { (root, _) -> walk(root) }
            } finally {
                picked.roots.forEach { it.first.release() }
            }
        }

        /** The phone's apps, listed again only after Android said one came or went, or [APPS_SAFETY_MS] after the last list. */
        fun apps(context: Context): Set<String> {
            val now = SystemClock.uptimeMillis()
            val changed = appsChanged
            apps?.let { if (changed == appsSeen && now - appsAt < APPS_SAFETY_MS) return it }
            return packages(context).also {
                apps = it
                appsAt = now
                appsSeen = changed
            }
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

/** wait's text match, the same as the computer's: case and accents ignored, any field holding the words. */
internal object WaitWords {
    private val MARKS = Regex("[\\u0300-\\u036f]")

    fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKD).replace(MARKS, "").lowercase()

    /** Whether any of [fields] holds [want], which is already folded. */
    fun holds(fields: List<CharSequence?>, want: String): Boolean = fields.any { it != null && fold(it.toString()).contains(want) }
}

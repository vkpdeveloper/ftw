package com.vkpdeveloper.ftw.link

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.link.LinkControl.Plan
import com.vkpdeveloper.ftw.link.LinkControl.Px
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.roundToInt

/**
 * `agent`: AI agents on a paired computer (through the computer's MCP server)
 * use the phone the way a person would: read the screen as a list of
 * numbered elements, act on one (tap, type, scroll…), get the settled screen
 * back, take screenshots, open apps. Full build only.
 *
 * What gates it: that computer's "AI agents" switch in Settings > Computers
 * (off until the person turns it on), and Control from computers with its
 * accessibility service. While a computer's agents use the phone, a
 * notification names them, with Stop; after Stop, that computer's agents
 * come back only once the person allows it on the phone. Agents work in Auto:
 * what the person asked for just happens, sends and posts included. A few
 * steps are the person's ([AgentRules.Step]): installing or removing apps,
 * paying or buying, card numbers, PINs and passwords, and security, account
 * and permission settings. Those are not done; the agent is told to hand them
 * over and the phone shows the person what to do. A burst of sends
 * ([AgentRules.BURST] a minute) waits for Allow, as does anything the computer
 * asks with `agent.ask`. Payment and banking apps, apps behind App lock, the
 * lock screen and a screen that is off stay out of reach. The screen is kept
 * on while an agent's request is under way and for [ScreenHold.AGENT_MS]
 * after the last one.
 */
object LinkAgent {
    const val FEATURE = "agent"

    /** Its row in Settings > Computers > (a computer). */
    const val ACCESS = "agents"

    const val START = "agent.start"
    const val END = "agent.end"
    const val SCREEN = "agent.screen"
    const val SCREENSHOT = "agent.screenshot"
    const val ACT = "agent.act"
    const val OPEN = "agent.open"
    const val ASK = "agent.ask"
    /** Several actions in one request, each settled before the next ([batch]). */
    const val BATCH = "agent.batch"
    /** Marks drawn on the screen for the person to see, by the pointer ([draw]). */
    const val DRAW = "agent.draw"
    /** A cue for the pointer from the computer: `done` (a result it checked holds) or `carry` (text it put on the clipboard). */
    const val CUE = "agent.cue"
    /** Plays the pointer's motions as animation alone, when the person asks to see them ([pointerTest]). */
    const val POINTER_TEST = "agent.pointer_test"
    val REQUESTS = setOf(START, END, SCREEN, SCREENSHOT, ACT, OPEN, ASK, BATCH, DRAW, CUE, POINTER_TEST, AgentTimers.REQUEST, AgentAppActions.REQUEST, BackgroundRules.REQUEST)

    /** Most steps in one [BATCH]. */
    const val MAX_STEPS = 20

    const val NO_SESSION = "No agent session"
    const val CONTROL_OFF = "Turn on Control from computers on the phone first"
    const val NOT_ALLOWED = "Not allowed on the phone"
    const val STOPPED = "Stopped on the phone: the person pressed Stop"
    /** The start of the answer when a step is the person's; the computer side matches it. */
    const val PERSON_STEP = "This step is for the person to do on the phone"
    const val BUSY = "Waiting for an OK on the phone"
    const val STALE = "The screen changed since that read. Read the screen again."
    private const val NOTIFY_OFF = "Turn on CalmOS notifications on the phone first. Agents show there, and you stop them there."
    private const val NOT_THIS_BUILD = "This phone's CalmOS build can't be controlled by agents"
    private const val RESTART_SERVICE =
        "Turn Control from computers off and on again in Android's Accessibility settings so it can read the screen"
    private const val NO_FIELD = "Tap a text field first, or say which one to type in"

    /**
     * What this phone takes in actions beyond the first protocol, for the
     * computer to use: `into` (the field to type in, by its words), `was` (an
     * element's words, to find it again once the screen moved) and `fresh`
     * (an app opened at its first screen), `timers` ([AgentTimers]),
     * `appActions` ([AgentAppActions]: `agent.actions` and the `app_action` action),
     * `draw` (`agent.draw`, [AgentMarks]) and `draw2` (its underline, strike,
     * spotlight, badge, tick and cross, which phones with only `draw` refuse),
     * `drawClears` (drawings clear by themselves, `clear_ms`), `cue`
     * (`agent.cue`), `pinch` (the `pinch` action) and `pointer_test`
     * (`agent.pointer_test`).
     */
    private val ACTS = listOf("into", "was", "fresh", AgentTimers.ACT, AgentAppActions.ACT, "draw", "draw2", AgentPointerRules.DRAW_CLEARS, "cue", "pinch", "pointer_test", BackgroundRules.ACT)
    private const val NO_GESTURE = "The phone did not take the gesture"
    private const val POINTER_OFF = "Show pointer is off (CalmOS Settings > Labs)"
    /** A pointer test stops starting motions after this long, well inside the computer's wait for it. */
    private const val POINTER_TEST_MAX_MS = 60_000L
    private const val OTHER_SCREEN = "That element number is from a read of another screen (the phone's own or the test display). Read the screen first"
    private const val INTENT_ON_TEST_DISPLAY =
        "Intents and app actions open on the phone's own screen, not the test display. Use dev_shell with am start --display and the display id from dev_status, or tap through the app."

    /** A computer's agents are ended after this long without a request. */
    const val IDLE_MS = 5 * 60_000L
    const val ASK_MS = 60_000L
    private const val SETTLE_MS = 3_000L
    private const val OPEN_SETTLE_MS = 5_000L
    /** Typing settles sooner and doesn't wait on spinners: suggestion lists spin while one types. */
    private const val TYPE_SETTLE_MS = 1_200L
    private const val LONG_PRESS_MS = 650L
    private const val SCROLL_MS = 350L
    /** After a tap meant to focus a field, input focus is looked for every [FOCUS_POLL_MS], up to this long. */
    private const val FOCUS_WAIT_MS = 300L
    /** How far up nested text fields are looked through for the one with the keyboard. */
    private const val NEST_DEPTH = 4
    private const val FOCUS_POLL_MS = 25L
    private const val MAX_VALUE = 200
    private const val WAIT_STEP_MS = 400L
    private const val MAX_WAIT_MS = 10_000L

    /** `nav` names agents may use. Locking and the volume stay with the person. */
    val NAV = setOf("back", "home", "recents", "notifications", "quick_settings")
    /** `nav`s that open the system's own screens, where every app's changes count toward settling. */
    private val SYSTEM_NAV = setOf("recents", "notifications", "quick_settings")
    private val DIRECTIONS = setOf("down", "up", "left", "right")

    /** One computer connection's agents. */
    private class Session(val connection: LinkConnection) {
        /** Names, in the order they started. Guarded by [lock]. */
        val agents = LinkedHashSet<String>()
        /** Each agent's last screen read, whose element numbers it acts on. Guarded by [lock]. */
        val reads = HashMap<String, AgentScreen.Reading>()
        /**
         * The reads that each agent's batches started from, newest last
         * ([AgentBases]). do_steps plans every step on one read, then may split
         * them into several batches with reads between; a later batch finds its
         * element numbers here as if the steps had gone in one; a read that a
         * batch's steps still name stays. Guarded by [lock].
         */
        val bases = HashMap<String, ArrayDeque<AgentScreen.Reading>>()
        @Volatile var lastUsed = SystemClock.uptimeMillis()
        /** When recent sends went out, for [AgentRules.BURST]. Guarded by [lock]. */
        val sends = ArrayDeque<Long>()
        val snaps = AtomicInteger(0)
        /**
         * One action at a time on each display, so two never cut each other's gestures off. Each Dev Mode
         * test display has its own, so an agent testing there doesn't wait while another's app settles.
         */
        private val acting = HashMap<Int, Mutex>()

        /** The lock for actions on [display] ([DevDisplay.current]). */
        fun actingOn(display: Int): Mutex = synchronized(acting) { acting.getOrPut(display) { Mutex() } }
        /**
         * One mark per agent, made when it starts and dropped when it ends, so work
         * bound to a session ([bound]) can tell a later session (after Stop, or after
         * the agent ended and started again) from its own. Guarded by [lock].
         */
        val marks = HashMap<String, Any>()
    }

    private class Ask(val connection: LinkConnection, val answer: CompletableDeferred<Boolean>)

    private val lock = Any()
    private val sessions = LinkedHashMap<LinkConnection, Session>()
    /** Stops pressed on the phone, per computer ([guarded]). */
    private val stops = AgentStops { SystemClock.elapsedRealtime() }
    private val asks = ConcurrentHashMap<Int, Ask>()
    private val askIds = AtomicInteger(1)
    @Volatile private var appContext: Context? = null
    @Volatile private var count = 0
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Whether any agent uses the phone now. */
    val active: Boolean get() = count > 0

    /** Agent requests under way now, of any computer. */
    private val calls = AtomicInteger(0)
    /** When an agent request last began or ended (uptime). */
    @Volatile private var lastCall = 0L
    /** Lets the screen go, and stops listening to it, once [ScreenHold.AGENT_MS] pass after the last request. */
    private val callsLapsed = Runnable {
        LinkControl.syncAwake()
        PhoneControlService.running?.refreshEvents()
    }

    /**
     * While agents use the phone, up to [ScreenHold.AGENT_MS] after their last request, the screen stays on
     * ([LinkControl.wantsAwake]) and the service listens to its changes ([PhoneControlService.refreshEvents]).
     */
    internal fun wantsAwake(): Boolean = ScreenHold.forAgents(count, calls.get(), SystemClock.uptimeMillis() - lastCall)

    /**
     * Runs one agent request ([handle], or [AgentWait]) with the screen held on, and for [ScreenHold.AGENT_MS] after.
     * [fingerprint] is the asking computer's, for what its notification says ([AgentActivity]).
     * [m] is the request: one made inside [agent]'s Dev Mode run names its test display ([DevDisplay.targetFor]).
     */
    internal suspend fun <T> calling(fingerprint: String, agent: String, m: JSONObject, block: suspend () -> T): T {
        calls.incrementAndGet()
        val request = AgentActivity.requestBegan(fingerprint)
        lastCall = SystemClock.uptimeMillis()
        // Before the request reads or acts, so it misses no change on the screen.
        PhoneControlService.running?.refreshEvents()
        LinkControl.syncAwake()
        try {
            // A Dev Mode run's own requests act on its test display; every other request on the phone's screen ([DevDisplay]).
            val display = if (BuildConfig.PHONE_SYNC_FULL) DevDisplay.context(fingerprint, DevDisplay.who(agent, m), DevDisplay.wanted(m), m.optBoolean(DevDisplay.HIDDEN)) else EmptyCoroutineContext
            return withContext(display) {
                try {
                    block()
                } finally {
                    if (BuildConfig.PHONE_SYNC_FULL) DevDisplay.stepEnded()
                }
            }
        } finally {
            lastCall = SystemClock.uptimeMillis()
            calls.decrementAndGet()
            main.removeCallbacks(callsLapsed)
            main.postDelayed(callsLapsed, ScreenHold.AGENT_MS)
            AgentActivity.requestEnded(request)
        }
    }

    // ---- requests ------------------------------------------------------------

    suspend fun handle(context: Context, connection: LinkConnection, type: String, m: JSONObject): JSONObject {
        if (!BuildConfig.PHONE_SYNC_FULL) throw LinkError.unsupported(NOT_THIS_BUILD)
        appContext = context.applicationContext
        val agent = AgentRules.name(m.optString("agent"))
        if (type == END) {
            end(context, connection, agent)
            return JSONObject()
        }
        return guarded(connection, agent) {
            if (type == START) AgentActivity.started(connection.fingerprint, agent, m.optString("app").ifBlank { null })
            calling(connection.fingerprint, agent, m) { if (type == START) start(context, connection, agent) else request(context, connection, type, m, agent) }
        }
    }

    /**
     * Runs one agent call so that Stop is final: an agent not yet told about a
     * Stop hears it now, and a call that was in flight when Stop was pressed
     * ends as [STOPPED] however it ended, so the computer passes that on
     * instead of starting the session again and sending the call once more.
     */
    internal suspend fun guarded(connection: LinkConnection, agentName: String, block: suspend () -> JSONObject): JSONObject {
        val agent = AgentRules.name(agentName)
        // One look: either this call hears of a Stop now, or any later Stop is one it was in.
        val fingerprint = connection.fingerprint
        val since = stops.begin(fingerprint, agent) ?: throw LinkError.denied(STOPPED)
        val result = try {
            block()
        } catch (e: LinkError) {
            if (stops.endedByStop(fingerprint, agent, since)) throw LinkError.denied(STOPPED)
            throw e
        }
        if (stops.endedByStop(fingerprint, agent, since)) throw LinkError.denied(STOPPED)
        return result
    }

    private suspend fun request(context: Context, connection: LinkConnection, type: String, m: JSONObject, agent: String): JSONObject {
        val session = sessionFor(connection, agent) ?: throw LinkError.failed(NO_SESSION)
        session.lastUsed = SystemClock.uptimeMillis()
        if (!LinkControl.available(context)) throw LinkError.denied(CONTROL_OFF)
        val service = PhoneControlService.running ?: throw LinkError.denied(CONTROL_OFF)
        try {
            val began = SystemClock.uptimeMillis()
            return when (type) {
                SCREEN -> {
                    // Only a read the agent asks for: the read after every action would be noise.
                    AgentPointer.reading()
                    val reading = read(context, service, session, agent, m.optBoolean("all"))
                    AgentActivity.did(context, session.connection.fingerprint, agent, AgentActivityRules.Doing.READING, reading.pkg)
                    reading.json().put("ms", timing(began).put("nodes", reading.kept.size))
                }
                SCREENSHOT -> {
                    AgentActivity.did(context, session.connection.fingerprint, agent, AgentActivityRules.Doing.LOOKING)
                    AgentScreen.screenshot(context, service, m.optInt("maxSize", 1280), m.optInt("quality", 70)).put("ms", timing(began))
                }
                // While the person is asked something, nothing acts: an agent could otherwise reach Allow in the shade.
                ACT -> {
                    if (asks.isNotEmpty()) throw LinkError.busy(BUSY)
                    session.actingOn(DevDisplay.current()).withLock { act(context, service, session, agent, m) }
                }
                OPEN -> {
                    if (asks.isNotEmpty()) throw LinkError.busy(BUSY)
                    session.actingOn(DevDisplay.current()).withLock { open(context, service, session, agent, m) }
                }
                BATCH -> {
                    if (asks.isNotEmpty()) throw LinkError.busy(BUSY)
                    session.actingOn(DevDisplay.current()).withLock { batch(context, service, session, agent, m) }
                }
                DRAW -> {
                    if (asks.isNotEmpty()) throw LinkError.busy(BUSY)
                    session.actingOn(DevDisplay.current()).withLock { draw(context, service, session, agent, m) }
                }
                ASK -> ask(context, session, agent, m)
                CUE -> {
                    val cue = m.optString("cue")
                    if (cue != "done" && cue != "carry") throw LinkError.unsupported("This phone does not know that cue")
                    // Only on this agent's own pointer, and never over the person's turn: a cue isn't an action.
                    if (AgentPointer.showsFor(session.connection.fingerprint, agent)) {
                        if (cue == "done") AgentPointer.done() else AgentPointer.carry(m.optString("text").take(LinkControl.MAX_TEXT))
                    }
                    JSONObject().put("done", true)
                }
                POINTER_TEST -> {
                    if (asks.isNotEmpty()) throw LinkError.busy(BUSY)
                    session.actingOn(DevDisplay.current()).withLock { pointerTest(context, service, session, agent, m) }
                }
                // Background runs ([BackgroundRules]): this agent's hidden display, its app moved onto the person's screen, or closed.
                BackgroundRules.REQUEST -> {
                    if (m.optString("op") == "show" && asks.isNotEmpty()) throw LinkError.busy(BUSY)
                    DevDisplay.hidden(context, service, session.connection.fingerprint, DevDisplay.who(agent, m), m)
                }
                AgentTimers.REQUEST -> AgentTimers.list(context, m.optString("pkg").trim())
                AgentAppActions.REQUEST -> AgentAppActions.list(context, m)
                else -> throw LinkError.unsupported()
            }
        } catch (e: LinkError) {
            if (type == ACT || type == OPEN || type == BATCH) shakeOn(e, session, agent)
            throw e
        } finally {
            session.lastUsed = SystemClock.uptimeMillis()
        }
    }

    /**
     * An action that didn't work shakes the pointer. A refusal (Stop, control
     * off, a question open) doesn't, nor does a session that ended meanwhile,
     * as on Stop while another computer's agent keeps the pointer up.
     */
    private fun shakeOn(e: LinkError, session: Session, agent: String) {
        if (e.code != "denied" && e.code != "busy" && isLive(session, agent)) AgentPointer.shake()
    }

    private suspend fun start(context: Context, connection: LinkConnection, agent: String): JSONObject {
        if (!LinkControl.available(context)) throw LinkError.denied(CONTROL_OFF)
        val service = PhoneControlService.running ?: throw LinkError.denied(CONTROL_OFF)
        if (!AgentScreen.canRead(service)) throw LinkError.unsupported(RESTART_SERVICE)
        if (!AgentNotices.canNotify(context)) throw LinkError.denied(NOTIFY_OFF)
        val fingerprint = connection.fingerprint
        // No question, even after a Stop: a run starts as soon as the computer asks.
        if (connection.closed) throw LinkError.failed(NO_SESSION)
        synchronized(lock) {
            val session = sessions.getOrPut(connection) { Session(connection) }
            session.agents += agent
            session.marks.getOrPut(agent) { Any() }
            session.lastUsed = SystemClock.uptimeMillis()
        }
        changed(context, fingerprint)
        val (w, h) = service.screenSize()
        return JSONObject()
            .put("w", w)
            .put("h", h)
            .put("sdk", Build.VERSION.SDK_INT)
            .put("typing", LinkTyping.supported())
            .put("screenshot", AgentScreen.canScreenshot(service))
            .put("release", Build.VERSION.RELEASE)
            .put("patch", Build.VERSION.SECURITY_PATCH)
            .put("model", Build.MODEL)
            .put("maker", Build.MANUFACTURER)
            .put("build", Build.DISPLAY)
            .put("acts", JSONArray(ACTS))
    }

    private fun end(context: Context, connection: LinkConnection, agent: String) {
        synchronized(lock) {
            val session = sessions[connection] ?: return
            session.agents.remove(agent)
            session.marks.remove(agent)
            session.reads.remove(agent)
            session.bases.remove(agent)
            if (session.agents.isEmpty()) sessions.remove(connection)
        }
        // The test display isn't closed here: the computer ends a session after a minute with no call, which
        // a run's pause can outlast. dev_finish closes it, and a run that was dropped loses it after its idle time.
        changed(context, connection.fingerprint)
    }

    /** Whether [agent] on [connection] has a session now, for [AgentInstall]. */
    internal fun hasSession(connection: LinkConnection, agent: String): Boolean = sessionFor(connection, AgentRules.name(agent)) != null

    /**
     * A check that holds while [agent]'s current session on [connection] goes on,
     * and never again once it ends, even if a new session starts on the same
     * connection; null when it has no session now. For work that outlives one call
     * (an APK arriving, a debugging-lane command).
     */
    internal fun bound(connection: LinkConnection, agent: String): (() -> Boolean)? {
        val name = AgentRules.name(agent)
        val mark = synchronized(lock) { sessionFor(connection, name)?.marks?.get(name) } ?: return null
        return { synchronized(lock) { sessionFor(connection, name)?.marks?.get(name) === mark } }
    }

    private fun sessionFor(connection: LinkConnection, agent: String): Session? = synchronized(lock) {
        sessions[connection]?.takeIf { !connection.closed && agent in it.agents }
    }

    /** Refuses an action whose session ended while it waited (Stop, the computer went away). */
    private fun ensureLive(session: Session, agent: String? = null) {
        if (!isLive(session, agent)) throw LinkError.failed(NO_SESSION)
    }

    private fun isLive(session: Session, agent: String? = null): Boolean =
        synchronized(lock) { sessions[session.connection] === session && (agent == null || agent in session.agents) }

    /**
     * The pointer gets to where an action happens first ([move]), which can
     * take most of a second: a Stop or an Allow question that came meanwhile
     * still keeps the action from happening.
     */
    private suspend fun led(session: Session, agent: String? = null, move: suspend () -> Unit) {
        move()
        ensureLive(session, agent)
        if (asks.isNotEmpty()) throw LinkError.busy(BUSY)
    }

    private suspend fun read(context: Context, service: PhoneControlService, session: Session, agent: String, all: Boolean): AgentScreen.Reading {
        val reading = AgentScreen.read(context, service, all, session.snaps.incrementAndGet())
        synchronized(lock) { session.reads[agent] = reading }
        return reading
    }

    private suspend fun ask(context: Context, session: Session, agent: String, m: JSONObject): JSONObject {
        val action = m.optString("action").trim()
        if (action.isEmpty()) throw LinkError.failed("Say what the agent wants to do")
        val detail = AgentRules.clean(m.optString("detail"), AgentRules.MAX_TEXT)
        val text = detail ?: AgentRules.sessionText(session.connection.peerName)
        return JSONObject().put("allowed", approve(context, session.connection, AgentRules.askTitle(agent, action), text))
    }

    // ---- the person's OK -------------------------------------------------------

    /** Shows a question with Allow and Don't allow; true only for Allow within [ASK_MS]. */
    private suspend fun approve(context: Context, connection: LinkConnection, title: String, text: String): Boolean {
        if (!AgentNotices.canNotify(context)) return false
        val id = askIds.getAndIncrement()
        val ask = Ask(connection, CompletableDeferred())
        asks[id] = ask
        var shown = false
        try {
            if (!AgentNotices.ask(context, id, title, text, ASK_MS)) return false
            shown = true
            AgentActivity.asking(context, true)
            return withTimeoutOrNull(ASK_MS) { ask.answer.await() } ?: false
        } finally {
            asks.remove(id)
            AgentNotices.cancelAsk(context, id)
            if (shown) AgentActivity.asking(context, false)
        }
    }

    private suspend fun confirm(context: Context, session: Session, title: String, text: String) {
        if (!approve(context, session.connection, title, text)) throw LinkError.denied(NOT_ALLOWED)
        ensureLive(session)
    }

    /** Allow or Don't allow on question [id]. */
    fun answer(id: Int, allowed: Boolean) {
        asks[id]?.answer?.complete(allowed)
    }

    // ---- actions -------------------------------------------------------------

    private sealed class Target {
        class Element(val reading: AgentScreen.Reading, val i: Int, val handle: AccessibilityNodeInfo) : Target()
        class Point(val x: Int, val y: Int) : Target()
    }

    /** The phone's own time for a request, for the computer's stats: `read` since [began]. */
    private fun timing(began: Long): JSONObject = JSONObject().put("read", SystemClock.uptimeMillis() - began)

    /**
     * What an action did: [how], the app [front] when it began, and how to
     * settle after it: at most [capMs], whether every app's changes count
     * ([anyApp]), the app that should come to the front ([wantPkg]; [mustFront]
     * fails a batch step when it doesn't), and whether spinners are waited on.
     * [extra] goes into the answer (`to`, `value`).
     */
    private class Acted(
        val how: String,
        val front: String?,
        val anyApp: Boolean = false,
        val capMs: Long = SETTLE_MS,
        val wantPkg: String? = null,
        val mustFront: Boolean = false,
        val spinners: Boolean = true,
        val extra: JSONObject? = null,
    )

    private suspend fun act(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): JSONObject {
        val began = SystemClock.uptimeMillis()
        // Marks were about the screen as it was; the action changes it.
        AgentPointer.clearMarks()
        val acted = action(context, service, session, agent, m)
        return done(context, service, session, agent, acted, m.optBoolean("settle", true), began)
    }

    /** One `agent.act` action (or a [batch] step), checked as always, without the settle after it. */
    private suspend fun action(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): Acted {
        val action = m.optString("action")
        AgentScreen.ensureAwake(context)
        val front = AgentScreen.foreground(service)
        front?.let { AgentScreen.ensureAllowedApp(context, it) }
        val nav = if (action == "nav") m.optString("nav") else null
        // On the test display only a test app is acted on; Back stays open, to return to it.
        if (nav == null) front?.let { DevDisplay.ensureAllowedThere(context, it) }
        AgentActivity.did(
            context, session.connection.fingerprint, agent, AgentActivityRules.act(action, nav),
            pkg = front.takeIf { action != "intent" && action != AgentAppActions.ACTION && nav == null }, what = AgentActivityRules.navTarget(nav),
        )
        AgentPointer.actor(session.connection.fingerprint, agent)
        return when (action) {
            "tap" -> Acted(press(context, service, session, agent, m, long = false), front)
            "long_press" -> Acted(press(context, service, session, agent, m, long = true), front)
            "type" -> typed(type(context, service, session, agent, m), front, submitted = m.optBoolean("submit"))
            "clear" -> typed(clear(context, service, session, agent, m), front)
            "scroll" -> Acted(scroll(context, service, session, agent, m), front)
            "swipe" -> Acted(swipe(service, session, m), front)
            "pinch" -> Acted(pinch(context, service, session, agent, m), front)
            "key" -> typed(key(context, service, session, agent, m), front, submitted = m.optString("key") == "enter")
            "nav" -> Acted(nav(context, service, session, m), front, anyApp = m.optString("nav") in SYSTEM_NAV)
            "focus" -> Acted(focus(context, service, session, agent, m), front)
            "set" -> set(context, service, session, agent, m, front)
            "intent", AgentAppActions.ACTION -> if (DevDisplay.hiddenHere && action == "intent") {
                hiddenIntent(context, session, m, front)
            } else if (DevDisplay.onTestDisplay) {
                throw LinkError.failed(if (DevDisplay.hiddenHere) BackgroundRules.APP_ACTIONS else INTENT_ON_TEST_DISPLAY)
            } else if (action == "intent") {
                intent(context, session, m, front)
            } else {
                appAction(context, session, m, front)
            }
            else -> throw LinkError.unsupported("This phone does not know the action \"$action\"")
        }
    }

    /**
     * Typing's settle: shorter, and not held up by suggestion lists that spin
     * while one types. Enter ([submitted]) may start a search or a send, so it
     * settles as any other action, waiting on spinners.
     */
    private fun typed(how: String, front: String?, submitted: Boolean = false): Acted =
        if (submitted) Acted(how, front) else Acted(how, front, capMs = TYPE_SETTLE_MS, spinners = false)

    private suspend fun open(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): JSONObject {
        val began = SystemClock.uptimeMillis()
        AgentPointer.actor(session.connection.fingerprint, agent)
        AgentPointer.clearMarks()
        val pkg = openApp(context, session, m)
        AgentActivity.did(context, session.connection.fingerprint, agent, AgentActivityRules.Doing.OPENING, pkg)
        return done(context, service, session, agent, opened(context, pkg), m.optBoolean("settle", true), began)
    }

    /** An app opened; `actions` says how many app actions it has ([AgentAppActions.count]), when it has any. */
    private fun opened(context: Context, pkg: String): Acted {
        val actions = AgentAppActions.count(context, pkg)
        return Acted("app", pkg, capMs = OPEN_SETTLE_MS, wantPkg = pkg, mustFront = true, extra = if (actions > 0) JSONObject().put("actions", actions) else null)
    }

    /** Opens the app `pkg` names, unless it is off-limits; returns its package. */
    private suspend fun openApp(context: Context, session: Session, m: JSONObject): String {
        val pkg = m.optString("pkg").trim()
        if (pkg.isEmpty()) throw LinkError.failed("Say which app to open")
        AgentScreen.ensureAllowedApp(context, pkg)
        if (DevDisplay.onTestDisplay) {
            // On Dev Mode's test display: there through the debugging lane, leaving the phone's screen as it is.
            ensureLive(session)
            DevDisplay.openHere(context, pkg, fresh = m.optBoolean("fresh"))
            return pkg
        }
        AgentScreen.ensureAwake(context)
        ensureLive(session)
        AgentPointer.shortcut()
        LinkApps.open(context, pkg, null, fresh = m.optBoolean("fresh"))
        return pkg
    }

    /**
     * The reply of an action: done, how, and once the screen settled, the new
     * screen (or why it can't be shown); `ms` holds the phone's own time for
     * the action (since [began]), the settle and the read.
     */
    private suspend fun done(
        context: Context,
        service: PhoneControlService,
        session: Session,
        agent: String,
        acted: Acted,
        settle: Boolean,
        began: Long,
    ): JSONObject {
        val actedAt = SystemClock.uptimeMillis()
        val ms = JSONObject().put("act", actedAt - began)
        val reply = result(acted).put("ms", ms)
        if (!settle) return reply
        AgentPointer.waiting { AgentScreen.settle(context, service, actedAt, acted.capMs, acted.front, acted.wantPkg, acted.anyApp, acted.spinners) }
        ms.put("settle", SystemClock.uptimeMillis() - actedAt)
        return screenAfter(context, service, session, agent, reply, ms)
    }

    /** `done`, `how`, and what else the action says ([Acted.extra]). */
    private fun result(acted: Acted): JSONObject {
        val json = JSONObject().put("done", true).put("how", acted.how)
        acted.extra?.let { extra -> for (key in extra.keys()) json.put(key, extra.get(key)) }
        return json
    }

    /** Adds the screen as it is now to [reply], or why it can't be shown, and the read's time and size to [ms]. */
    private suspend fun screenAfter(
        context: Context,
        service: PhoneControlService,
        session: Session,
        agent: String,
        reply: JSONObject,
        ms: JSONObject,
    ): JSONObject {
        val began = SystemClock.uptimeMillis()
        try {
            val reading = read(context, service, session, agent, all = false)
            reply.put("screen", reading.json())
            ms.put("nodes", reading.kept.size)
        } catch (e: LinkError) {
            reply.put("screen", JSONObject.NULL).put("blocked", e.message)
        }
        ms.put("read", SystemClock.uptimeMillis() - began)
        return reply
    }

    /**
     * `agent.batch`: up to [MAX_STEPS] steps in order, each an `agent.act`
     * action (`intent` and `set` among them), an `open` or a `wait`, with the
     * same checks as on its own and a settle after each. Element numbers in
     * every step are from the agent's read before the batch, or before an
     * earlier batch ([Session.bases]; found again on a fresh read, and kept
     * while `keep` names it). It stops at the
     * first step that fails or is the person's; `steps` says how each one
     * went, and the screen comes once, at the end.
     */
    private suspend fun batch(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): JSONObject {
        val steps = m.optJSONArray("steps")
        if (steps == null || steps.length() == 0) throw LinkError.failed("Say which steps to take")
        if (steps.length() > MAX_STEPS) throw LinkError.failed("At most $MAX_STEPS steps go in one request")
        // The snaps this batch's steps name, and those the computer says later batches will (`keep`), so a run of fresh opens can't push them out.
        val later = m.optJSONArray("keep")
        val named = AgentBases.named((0 until steps.length()).map { steps.optJSONObject(it) }) { step -> step?.takeIf { it.has("snap") }?.optInt("snap") } +
            (0 until (later?.length() ?: 0)).map { later!!.optInt(it) }
        synchronized(lock) {
            val last = session.reads[agent]
            if (last != null) AgentBases.keep(session.bases.getOrPut(agent) { ArrayDeque() }, last, named) { it.snap }
        }
        AgentPointer.actor(session.connection.fingerprint, agent)
        AgentPointer.clearMarks()
        var actMs = 0L
        var settleMs = 0L
        val results = JSONArray()
        for (k in 0 until steps.length()) {
            val began = SystemClock.uptimeMillis()
            try {
                val step = steps.optJSONObject(k) ?: throw LinkError.failed("Step ${k + 1} isn't one")
                if (asks.isNotEmpty()) throw LinkError.busy(BUSY)
                ensureLive(session, agent)
                val acted = when (step.optString("action")) {
                    "open" -> openApp(context, session, step).let { pkg ->
                        AgentActivity.did(context, session.connection.fingerprint, agent, AgentActivityRules.Doing.OPENING, pkg)
                        opened(context, pkg)
                    }
                    "wait" -> null.also {
                        AgentActivity.did(context, session.connection.fingerprint, agent, AgentActivityRules.Doing.WAITING)
                        AgentPointer.waiting { waitFor(context, service, step) }
                    }
                    else -> action(context, service, session, agent, step)
                }
                val actedAt = SystemClock.uptimeMillis()
                actMs += actedAt - began
                if (acted != null && step.optBoolean("settle", true)) {
                    AgentPointer.waiting { AgentScreen.settle(context, service, actedAt, acted.capMs, acted.front, acted.wantPkg, acted.anyApp, acted.spinners) }
                    settleMs += SystemClock.uptimeMillis() - actedAt
                    val want = acted.wantPkg
                    val inFront = AgentScreen.foreground(service)
                    // On a test display whose windows the phone doesn't list, nothing says what's in front: the open stands.
                    if (acted.mustFront && want != null && inFront != want && !(DevDisplay.onTestDisplay && inFront == null)) {
                        throw LinkError.failed("${AgentScreen.appLabel(context, want)} did not come to the front")
                    }
                }
                results.put(if (acted != null) result(acted) else JSONObject().put("done", true).put("how", "wait"))
            } catch (e: LinkError) {
                shakeOn(e, session, agent)
                results.put(JSONObject().put("error", e.message ?: "Something went wrong on the phone").put("code", e.code))
                break
            }
        }
        ensureLive(session, agent)
        val ms = JSONObject().put("act", actMs).put("settle", settleMs).put("steps", results.length())
        return screenAfter(context, service, session, agent, JSONObject().put("steps", results), ms).put("ms", ms)
    }

    /**
     * `agent.draw`: the pointer draws `marks` ([AgentMarks]) for the person to
     * see, after wiping what is drawn when `clear` says so. A mark's element
     * (`i`, `snap`, `was`) is found as a tap finds it, and its bounds go into
     * the mark. Every mark is checked before anything changes on the screen.
     * Drawing leaves the app as it was, so there is no settle and no read.
     * What is drawn clears by itself `clear_ms` after it is done
     * ([AgentPointerRules.clearAfterMs]), or stays when that is 0.
     */
    private suspend fun draw(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): JSONObject {
        val began = SystemClock.uptimeMillis()
        val clear = m.optBoolean("clear")
        val marks = m.optJSONArray("marks") ?: JSONArray()
        if (marks.length() == 0 && !clear) throw LinkError.failed("Send marks to draw, or clear: true to wipe the drawing")
        val cannot = when {
            !AgentPointer.enabled(context) -> "Turn on Show pointer in CalmOS Settings > Labs on the phone to draw on its screen"
            DevDisplay.onTestDisplay -> "Drawing shows on the phone's own screen, not on Dev Mode's test display"
            else -> null
        }
        if (cannot != null) {
            // Nothing is drawn there, so a wipe has nothing to do.
            if (marks.length() == 0) return JSONObject().put("done", true).put("drawn", 0).put("ms", JSONObject().put("act", 0))
            throw LinkError.failed(cannot)
        }
        AgentScreen.ensureAwake(context)
        for (k in 0 until minOf(marks.length(), AgentMarks.MAX)) {
            val mark = marks.optJSONObject(k) ?: continue
            if (!mark.has("i") || mark.isNull("i")) continue
            val found = try {
                element(context, service, session, agent, mark)
            } catch (e: LinkError) {
                throw LinkError(e.code, "Mark ${k + 1}: ${e.message}")
            }
            val bounds = found.reading.kept[found.i]
            mark.put("l", bounds.l).put("t", bounds.t).put("r", bounds.r).put("b", bounds.b)
        }
        val (w, h) = service.screenSize()
        val parsed = AgentMarks.parse(marks, w, h, context.resources.displayMetrics.density)
        AgentPointer.actor(session.connection.fingerprint, agent)
        if (clear) AgentPointer.clearMarks()
        if (parsed.isNotEmpty()) {
            AgentActivity.did(context, session.connection.fingerprint, agent, AgentActivityRules.Doing.DRAWING)
            // An earlier drawing's clear, due while this one draws, would cut it short.
            AgentPointer.clearMarksAfter(0)
            val drawn = AgentPointer.draw(parsed)
            AgentPointer.clearMarksAfter(AgentPointerRules.clearAfterMs(m))
            when (drawn) {
                AgentPointer.Drawn.DONE -> Unit
                AgentPointer.Drawn.NOT_UP ->
                    throw LinkError.failed("The pointer isn't on the phone's screen right now (it steps aside while the person answers something there). Try again in a moment.")
                AgentPointer.Drawn.CUT ->
                    throw LinkError.failed("Another agent acted on the phone and cleared the drawing before the pointer finished it. Draw again once it's done.")
                AgentPointer.Drawn.STALLED -> throw LinkError.failed("The pointer didn't finish drawing in time. Try again in a moment.")
            }
        }
        return JSONObject().put("done", true).put("drawn", parsed.size).put("ms", JSONObject().put("act", SystemClock.uptimeMillis() - began))
    }

    /**
     * A pointer test, only when the person asks to see the pointer's motions:
     * each named motion (`motions`, or "all") plays as animation alone, about
     * the screen's middle, and nothing on the phone is touched. With Show
     * pointer off nothing plays, and the answer says so (`on` false); the
     * switch stays the person's. `calm`: Remove animations is on, so motions
     * jump and effects hold still. `results`: each motion, played or why not.
     */
    private suspend fun pointerTest(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): JSONObject {
        val names = m.optJSONArray("motions")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val picked = AgentPointerTestRules.pick(names)
        val results = JSONArray()
        fun result(motion: String, why: String?) = results.put(JSONObject().put("motion", motion).put("played", why == null).apply { if (why != null) put("why", why) })
        val on = AgentPointer.switchedOn(context)
        val began = SystemClock.uptimeMillis()
        val blocked: String? = when {
            !on -> POINTER_OFF
            DevDisplay.onTestDisplay -> "the pointer doesn't show on the test display"
            else -> {
                AgentPointer.actor(session.connection.fingerprint, agent)
                if (AgentPointer.up()) null else AgentPointer.NOT_UP
            }
        }
        val (w, h) = service.screenSize()
        val density = context.resources.displayMetrics.density
        for (motion in picked.motions) {
            val skip = blocked ?: if (SystemClock.uptimeMillis() - began > POINTER_TEST_MAX_MS) "the test ran out of time" else null
            result(motion, skip ?: AgentPointer.demo(motion, w, h, density))
        }
        if (blocked == null) AgentPointer.demoDone()
        return JSONObject()
            .put("on", on)
            .put("calm", AgentPointer.calm)
            .put("results", results)
            .put("unknown", JSONArray(picked.unknown))
            .put("motions", JSONArray(AgentPointerTestRules.MOTIONS))
            .put("ms", JSONObject().put("act", SystemClock.uptimeMillis() - began))
    }

    /** A `wait` step: `ms`, or until `until` shows on screen, at most `ms`. */
    private suspend fun waitFor(context: Context, service: PhoneControlService, step: JSONObject) {
        val ms = step.optLong("ms", 1_000L).coerceIn(100L, MAX_WAIT_MS)
        val until = step.optString("until").trim()
        if (until.isEmpty()) {
            delay(ms)
            return
        }
        val deadline = SystemClock.uptimeMillis() + ms
        while (true) {
            val r = AgentScreen.read(context, service, false, -1)
            if (AgentTree.find(r.nodes, r.kept, until, AgentTree.Field.TEXT) != null ||
                AgentTree.find(r.nodes, r.kept, until, AgentTree.Field.ID) != null
            ) {
                return
            }
            val left = deadline - SystemClock.uptimeMillis()
            if (left <= 0) throw LinkError.failed("\"${AgentRules.cap(until, 60)}\" did not show within $ms ms")
            delay(minOf(WAIT_STEP_MS, left))
        }
    }

    /**
     * What the request points at: `i` (with `snap`) from this agent's last
     * read, else the first of `text`, `desc` and `view_id` found on a fresh
     * read ([AgentTree.find]), else `x` and `y`. [textIsTarget] is false for
     * typing, where `text` is what to type. Never `id`: every request carries
     * its own number there.
     */
    private suspend fun target(
        context: Context,
        service: PhoneControlService,
        session: Session,
        agent: String,
        m: JSONObject,
        preferEdit: Boolean = false,
        textIsTarget: Boolean = true,
    ): Target? {
        if (m.has("i") && !m.isNull("i")) return element(context, service, session, agent, m)
        val keys = listOfNotNull(
            if (textIsTarget) "text" to AgentTree.Field.TEXT else null,
            "into" to AgentTree.Field.TEXT,
            "desc" to AgentTree.Field.DESC,
            "view_id" to AgentTree.Field.ID,
        )
        for ((key, field) in keys) {
            val query = m.optString(key).trim()
            if (!m.has(key) || query.isEmpty()) continue
            val reading = AgentScreen.read(context, service, false, -1)
            val found = AgentTree.find(reading.nodes, reading.kept, query, field, preferEdit)
                ?: throw LinkError.failed("No element matches \"${AgentRules.cap(query, 60)}\"")
            return Target.Element(reading, found.i, reading.handle(found.i) ?: throw LinkError.failed(STALE))
        }
        if (m.has("x") && m.has("y")) {
            val x = m.optDouble("x")
            val y = m.optDouble("y")
            val (w, h) = DevDisplay.size(service)
            if (!x.isFinite() || !y.isFinite() || x < 0 || y < 0 || x >= w || y >= h) {
                throw LinkError.failed("That point is outside the screen, which is $w×$h")
            }
            return Target.Point(x.roundToInt().coerceIn(0, w - 1), y.roundToInt().coerceIn(0, h - 1))
        }
        return null
    }

    /**
     * Element [i] of the agent's last read. Its view is checked first: still
     * the same and where it was, it is used as it is (also when only its words
     * changed, for a picker's value or a counter, [AgentTree.sameValueView]);
     * moved or rebuilt, it is found again on a fresh read when exactly one
     * view there is it, or failing that, exactly one view shows its old words
     * (`was`, [AgentTree.sameWords]); else the agent reads again.
     */
    private suspend fun element(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): Target.Element {
        val was = m.optString("was").trim()
        suspend fun byWords(read: AgentScreen.Reading?): Target.Element {
            if (was.isEmpty()) throw LinkError.failed(STALE)
            val fresh = read ?: AgentScreen.read(context, service, false, -1)
            val k = AgentTree.sameWords(fresh.nodes, fresh.kept, was) ?: throw LinkError.failed(STALE)
            return Target.Element(fresh, k, fresh.handle(k) ?: throw LinkError.failed(STALE))
        }
        val last = synchronized(lock) { session.reads[agent] } ?: throw LinkError.failed("Read the screen first")
        // Element numbers belong to the screen they were read on: the phone's own, or the test display.
        if (last.display != DevDisplay.current()) throw LinkError.failed(OTHER_SCREEN)
        val snap = if (m.has("snap")) m.optInt("snap", last.snap) else last.snap
        // An earlier read that a batch started from: a do_steps split into batches, read again between them.
        val reading = if (snap == last.snap) last else synchronized(lock) { session.bases[agent]?.let { AgentBases.find(it, snap) { r -> r.snap } } } ?: return byWords(null)
        if (reading.display != DevDisplay.current()) throw LinkError.failed(OTHER_SCREEN)
        val i = m.optInt("i", -1)
        if (i !in reading.kept.indices) {
            if (was.isNotEmpty()) return byWords(null)
            throw LinkError.failed("There is no element $i on the last screen read")
        }
        val then = reading.node(i)
        val handle = reading.handle(i)
        // Only the latest read acts on its own handle. An earlier batch's read only says which element was meant: it is found
        // again on a fresh read, so what the press does (and whether the person is asked) is judged on the screen as it is now.
        if (reading === last && handle != null && runCatching { handle.refresh() }.getOrDefault(false)) {
            val now = AgentScreen.describe(handle)
            val unmoved = now.l == then.l && now.t == then.t && now.r == then.r && now.b == then.b
            val inPicker = AgentTree.insidePicker(reading.nodes, reading.kept, i)
            if (unmoved && (AgentTree.same(then, now) || AgentTree.sameValueView(then, now, inPicker))) return Target.Element(reading, i, handle)
        }
        val fresh = AgentScreen.read(context, service, false, -1)
        val again = AgentTree.relocate(then, fresh.nodes, fresh.kept) ?: return byWords(fresh)
        return Target.Element(fresh, again, fresh.handle(again) ?: throw LinkError.failed(STALE))
    }

    /** Tap or long press: the view's own click when it has one, else a touch at its middle. Asks first for send, post or pay. */
    private suspend fun press(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject, long: Boolean): String {
        val target = target(context, service, session, agent, m)
            ?: throw LinkError.failed("Say what to ${if (long) "long press" else "tap"}: an element number, its text, or x and y")
        when (target) {
            is Target.Element -> {
                val r = target.reading
                val pressed = AgentTree.pressable(r.nodes, r.kept, target.i, long)
                checkPress(context, session, agent, r, target.i, pressed, long)
                if (pressed != null) {
                    val handle = if (pressed == target.i) target.handle else r.handle(pressed)
                    val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
                    // The pointer lands first and the click goes with its press.
                    if (handle != null) {
                        led(session) { AgentPointer.tap(handle, long) }
                        if (runCatching { handle.performAction(action) }.getOrDefault(false)) return "node"
                    }
                    val k = r.kept[target.i]
                    touch(service, session, k.cx, k.cy, long, pointed = handle != null)
                    return "gesture"
                }
                val k = r.kept[target.i]
                touch(service, session, k.cx, k.cy, long)
            }
            is Target.Point -> {
                // Only a test app shows on the test display; with no element list there, the touch goes as it is.
                val r = AgentScreen.readForPoint(context, service)
                val hit = r?.let { AgentTree.hit(it.nodes, it.kept, target.x, target.y, long) }
                if (r != null && hit != null) checkPress(context, session, agent, r, hit, hit, long)
                touch(service, session, target.x, target.y, long)
            }
        }
        return "gesture"
    }

    /**
     * Before a press: a step that is the person's is handed to them and not
     * done; a send or post counts toward [AgentRules.BURST].
     */
    private suspend fun checkPress(
        context: Context,
        session: Session,
        agent: String,
        r: AgentScreen.Reading,
        i: Int,
        pressed: Int?,
        long: Boolean,
    ) {
        val (texts, ids) = AgentTree.labels(r.nodes, r.kept, pressed ?: i)
        val own = r.node(i)
        val all = texts + listOfNotNull(own.shownText, own.shownDesc)
        val allIds = ids + listOfNotNull(own.id)
        val label = AgentTree.label(r.nodes, r.kept, i) ?: pressed?.let { AgentTree.label(r.nodes, r.kept, it) }
        // A message's text inside a row that holds the press (a chat saying "pay me back") is not the button's.
        val (stepTexts, stepIds) = if (pressed == null || pressed == i) all to allIds else texts to ids
        AgentRules.pressStep(r.pkg, stepTexts, stepIds)?.let { handOff(context, agent, it, r.pkg, r.app, label) }
        if (!long && AgentRules.isSend(stepTexts, stepIds)) countSend(context, session, agent)
    }

    /** Tells the person on the phone that [step] is theirs, and the agent the same; never returns. */
    private fun handOff(context: Context, agent: String, step: AgentRules.Step, pkg: String, app: String, label: String?, field: AgentHandOff.Field? = null): Nothing {
        val given = AgentWait.handedOff(context, AgentHandOff.Kind.of(step), pkg, label, field)
        AgentNotices.handOff(context, pkg, AgentRules.stepTitle(agent), AgentRules.stepText(step, app, label), given.id)
        throw LinkError.denied("$PERSON_STEP. ${step.what} stay with them.")
    }

    /** Counts a send; past [AgentRules.BURST] in [AgentRules.BURST_MS], asks the person before going on. */
    private suspend fun countSend(context: Context, session: Session, agent: String) {
        val now = SystemClock.uptimeMillis()
        val burst = synchronized(lock) {
            while (session.sends.isNotEmpty() && now - session.sends.first() > AgentRules.BURST_MS) session.sends.removeFirst()
            session.sends.addLast(now)
            session.sends.size > AgentRules.BURST
        }
        if (!burst) return
        confirm(context, session, AgentRules.burstTitle(agent), AgentRules.BURST_TEXT)
        synchronized(lock) { session.sends.clear() }
    }

    /** A touch at (x, y); [pointed] when the pointer already pressed there, for a click that didn't take. */
    private suspend fun touch(service: PhoneControlService, session: Session, x: Int, y: Int, long: Boolean, pointed: Boolean = false) {
        gesture(service, session, Plan.Press(Px(x.toFloat(), y.toFloat()), if (long) LONG_PRESS_MS else LinkControl.TAP_MS), pointed)
    }

    private suspend fun gesture(service: PhoneControlService, session: Session, plan: Plan, pointed: Boolean = false, scroll: String? = null) {
        val played = CompletableDeferred<Unit>()
        if (DevDisplay.onTestDisplay) {
            // The pointer drawn over apps belongs to the phone's own screen, so it stays out of the test display's gestures.
            if (service.perform(plan) { played.complete(Unit) }) {
                withTimeoutOrNull(LinkControl.waitMs(plan)) { played.await() }
                return
            }
            if (!DevDisplay.inputGesture(service, plan)) throw LinkError.failed(NO_GESTURE)
            return
        }
        // The pointer gets to the start first; its press or drag then plays with the gesture.
        if (!pointed) led(session) { AgentPointer.gesture(plan, scroll) }
        // The person's touches fade the pointer; this one is the agent's own.
        AgentPointer.touching(plan)
        if (!service.perform(plan) { played.complete(Unit) }) throw LinkError.failed(NO_GESTURE)
        withTimeoutOrNull(LinkControl.waitMs(plan)) { played.await() }
    }

    /**
     * The text field an action types in: the target's (or one inside it),
     * else the one with the keyboard, else the only field on screen, tapped
     * first so it takes the keyboard.
     */
    private suspend fun field(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject, textIsTarget: Boolean): AccessibilityNodeInfo? {
        return when (val target = target(context, service, session, agent, m, preferEdit = true, textIsTarget = textIsTarget)) {
            is Target.Element -> {
                val r = target.reading
                val editable = AgentTree.editableIn(r.nodes, r.kept, target.i)
                if (editable != null) return (if (editable == target.i) target.handle else r.handle(editable))
                // Not a field itself: tap it (asking first, as any tap would), then type where the keyboard went.
                checkPress(context, session, agent, r, target.i, AgentTree.pressable(r.nodes, r.kept, target.i), long = false)
                ensureLive(session)
                val before = inputFocus(service)
                led(session) { AgentPointer.tap(target.handle) }
                val clicked = runCatching { target.handle.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
                if (!clicked) r.kept[target.i].let { touch(service, session, it.cx, it.cy, long = false, pointed = true) }
                focusMoved(service, before)
            }
            is Target.Point -> {
                val r = AgentScreen.readForPoint(context, service)
                val hit = r?.let { AgentTree.hit(it.nodes, it.kept, target.x, target.y) }
                if (r != null && hit != null) checkPress(context, session, agent, r, hit, hit, long = false)
                ensureLive(session)
                val before = inputFocus(service)
                touch(service, session, target.x, target.y, long = false)
                val now = focusMoved(service, before)
                // A field at the point is the one meant, even when another kept the focus.
                val meant = if (r == null) null else hit?.let { AgentTree.editableIn(r.nodes, r.kept, it) }?.let { r.handle(it) }
                if (meant == null) now else AgentTree.typingField(meant, before, now, now?.isEditable == true)
            }
            null -> inputFocus(service) ?: onlyField(context, service, session)
        }
    }

    /** The only text field on screen, focused with its own click; null when there is none or more than one. */
    private suspend fun onlyField(context: Context, service: PhoneControlService, session: Session): AccessibilityNodeInfo? {
        val r = AgentScreen.read(context, service, false, -1)
        val k = AgentTree.onlyEditable(r.nodes, r.kept) ?: return null
        val handle = r.handle(k) ?: return null
        ensureLive(session)
        return focused(service, session, handle)
    }

    /**
     * [field] with input focus: as it is when it has it, else clicked (or
     * focused) first, and then the view that took the focus. A browser's
     * address bar takes typing and Enter only while it is being edited, which
     * a click starts.
     */
    private suspend fun focused(service: PhoneControlService, session: Session, field: AccessibilityNodeInfo): AccessibilityNodeInfo {
        runCatching { field.refresh() }
        if (field.isFocused) return field
        val before = inputFocus(service)
        led(session) { AgentPointer.tap(field) }
        val took = runCatching { field.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false) ||
            runCatching { field.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }.getOrDefault(false)
        if (!took) return field
        val now = focusMoved(service, before)
        // Another field kept the focus: ask for it once more, and type in the one meant, never that one.
        if (now != null && now == before) runCatching { field.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        return AgentTree.typingField(field, before, now, now?.isEditable == true)
    }

    /**
     * Focuses [field] for typing with the keys; fails when another field
     * still has input focus after [FOCUS_WAIT_MS], since the keys would go there.
     */
    private suspend fun keysInto(service: PhoneControlService, field: AccessibilityNodeInfo) {
        runCatching { field.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        val deadline = SystemClock.uptimeMillis() + FOCUS_WAIT_MS
        while (true) {
            val now = inputFocus(service)
            // Flutter and Compose nest one editable view in another: the keyboard on either is on the field meant,
            // unless the one with the keyboard is a secret field ([checkTyping] looked at [field] alone), so it waits.
            val sameField = now != null && !isSecret(now) && (nested(now, field) || nested(field, now))
            if (now == null || now == field || !now.isEditable || sameField) return
            if (SystemClock.uptimeMillis() >= deadline) throw LinkError.failed("Another field kept the keyboard")
            delay(FOCUS_POLL_MS)
        }
    }

    /** Whether [inner] is inside [outer], looking up to [NEST_DEPTH] parents. */
    private fun nested(inner: AccessibilityNodeInfo, outer: AccessibilityNodeInfo): Boolean {
        var node = runCatching { inner.parent }.getOrNull()
        repeat(NEST_DEPTH) {
            if (node == null) return false
            if (node == outer) return true
            node = runCatching { node?.parent }.getOrNull()
        }
        return false
    }

    private fun inputFocus(service: PhoneControlService): AccessibilityNodeInfo? = DevDisplay.focusedInput(service)

    /** The view with input focus once it is another than [before] (a tap moved it), looked for up to [FOCUS_WAIT_MS]; else whichever has it. */
    private suspend fun focusMoved(service: PhoneControlService, before: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + FOCUS_WAIT_MS
        while (true) {
            val now = inputFocus(service)
            if (now != null && now != before) return now
            if (SystemClock.uptimeMillis() >= deadline) return now
            delay(FOCUS_POLL_MS)
        }
    }

    private suspend fun type(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): String {
        val text = m.optString("text").take(LinkControl.MAX_TEXT)
        val replace = m.optBoolean("replace", true)
        val submit = m.optBoolean("submit")
        val field = focused(service, session, field(context, service, session, agent, m, textIsTarget = false) ?: throw LinkError.failed(NO_FIELD))
        checkTyping(context, agent, field, text)
        ensureLive(session)
        led(session) { AgentPointer.type(field, text) }
        val next = if (replace) text else AgentScreen.currentText(field) + text
        var how = "node"
        if (!setText(field, next)) {
            // The field doesn't take text from accessibility: type it as the keyboard would (Android 13+).
            how = "keyboard"
            if (!LinkTyping.supported()) throw LinkError.failed("This field didn't take the text")
            keysInto(service, field)
            if (replace) {
                service.key("select_all")
                if (text.isEmpty()) service.key("backspace")
            }
            if (text.isNotEmpty() && !service.type(text)) throw LinkError.failed(NO_FIELD)
        }
        if (submit) enter(context, service, session, agent, field)
        return how
    }

    /** Whether [field] is a password or other secret field, by its input type, id, hint or description. */
    private fun isSecret(field: AccessibilityNodeInfo): Boolean {
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) runCatching { field.hintText?.toString() }.getOrNull() else null
        return AgentScreen.isPassword(field) || AgentRules.isSecretField(field.viewIdResourceName, hint, field.contentDescription?.toString())
    }

    /** Before typing [text] in [field]: a password, a card number or a secret field is the person's to type. */
    private fun checkTyping(context: Context, agent: String, field: AccessibilityNodeInfo, text: String) {
        runCatching { field.refresh() }
        val pkg = field.packageName?.toString().orEmpty()
        val fieldHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) field.hintText?.toString() else null
        if (isSecret(field) || AgentRules.hasCardNumber(text)) {
            handOff(context, agent, AgentRules.Step.SECRET, pkg, AgentScreen.appLabel(context, pkg), fieldHint, AgentHandOff.Field.of(field))
        }
    }

    private suspend fun clear(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): String {
        val field = field(context, service, session, agent, m, textIsTarget = true) ?: throw LinkError.failed(NO_FIELD)
        ensureLive(session)
        led(session) { AgentPointer.type(field) }
        if (setText(field, "")) return "node"
        if (!LinkTyping.supported()) throw LinkError.failed("This field didn't clear")
        keysInto(service, field)
        if (!service.key("select_all") || !service.key("backspace")) throw LinkError.failed(NO_FIELD)
        return "keyboard"
    }

    /** Sets a field's whole text and puts the cursor at its end. */
    private fun setText(field: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!runCatching { field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)) return false
        val end = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, text.length)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, text.length)
        }
        runCatching { field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, end) }
        return true
    }

    /**
     * Enter in [field]. Unless the field is for a search or an address, it
     * may send a message, so it counts toward [AgentRules.BURST].
     */
    private suspend fun enter(context: Context, service: PhoneControlService, session: Session, agent: String, field: AccessibilityNodeInfo) {
        runCatching { field.refresh() }
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) field.hintText?.toString() else null
        val search = AgentRules.isSearchField(
            id = AgentTree.shortId(field.viewIdResourceName),
            hint = hint,
            cls = field.className?.toString(),
            desc = field.contentDescription?.toString(),
            inSearchView = AgentScreen.inSearchView(field),
        )
        if (!search) countSend(context, session, agent)
        ensureLive(session)
        led(session) { AgentPointer.key(field) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            runCatching { field.performAction(AccessibilityAction.ACTION_IME_ENTER.id) }.getOrDefault(false)
        ) {
            return
        }
        if (LinkTyping.supported() && service.key("enter")) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            throw LinkError.unsupported("Pressing Enter needs Android 11 or newer. Tap the send or search button instead.")
        }
        throw LinkError.failed("The field didn't take Enter")
    }

    private suspend fun key(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): String {
        val key = m.optString("key")
        if (key !in LinkControl.KEYS) throw LinkError.unsupported("This phone does not know the key $key")
        if (key == "enter") {
            val field = DevDisplay.focusedInput(service) ?: throw LinkError.failed(NO_FIELD)
            enter(context, service, session, agent, field)
            return "keyboard"
        }
        if (!LinkTyping.supported()) throw LinkError.unsupported("Keys need Android 13 or newer. Use type to change a field's text.")
        ensureLive(session)
        if (AgentPointer.showing) led(session) { AgentPointer.key(inputFocus(service)) }
        if (!service.key(key)) throw LinkError.failed(NO_FIELD)
        // What copy or cut took rides the pointer until it's pasted.
        if (key == "copy" || key == "cut") AgentPointer.carryFrom(inputFocus(service))
        return "keyboard"
    }

    private suspend fun nav(context: Context, service: PhoneControlService, session: Session, m: JSONObject): String {
        val nav = m.optString("nav")
        if (nav !in NAV) throw LinkError.unsupported("This phone does not know $nav")
        ensureLive(session)
        if (DevDisplay.onTestDisplay) return DevDisplay.nav(context, service, nav)
        led(session) { AgentPointer.nav(nav) }
        if (!service.nav(nav)) throw LinkError.unsupported("This phone can't do that")
        return "system"
    }

    private suspend fun swipe(service: PhoneControlService, session: Session, m: JSONObject): String {
        val (w, h) = DevDisplay.size(service)
        val points = listOf("x1", "y1", "x2", "y2").map { m.optDouble(it) }
        if (points.any { !it.isFinite() }) throw LinkError.failed("Say where the swipe starts and ends: x1, y1, x2, y2")
        val (x1, y1, x2, y2) = points
        if (listOf(x1, x2).any { it < 0 || it >= w } || listOf(y1, y2).any { it < 0 || it >= h }) {
            throw LinkError.failed("That swipe goes outside the screen, which is $w×$h")
        }
        val ms = m.optInt("ms", 300).coerceIn(50, 5_000).toLong()
        ensureLive(session)
        gesture(service, session, Plan.Drag(listOf(Px(x1.toFloat(), y1.toFloat()), Px(x2.toFloat(), y2.toFloat())), 0, ms))
        return "gesture"
    }

    /**
     * Pinch: two fingers apart (`zoom` in) or together (out) around the
     * target, or the screen's middle with none.
     */
    private suspend fun pinch(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): String {
        val zoom = m.optString("zoom", "in").lowercase()
        if (zoom != "in" && zoom != "out") throw LinkError.failed("Say which way to zoom: in or out")
        val (w, h) = DevDisplay.size(service)
        val (cx, cy) = when (val target = target(context, service, session, agent, m)) {
            is Target.Element -> target.reading.kept[target.i].let { (it.l + it.r) / 2f to (it.t + it.b) / 2f }
            is Target.Point -> target.x.toFloat() to target.y.toFloat()
            null -> w / 2f to h / 2f
        }
        ensureLive(session)
        gesture(service, session, LinkControl.pinch(cx, cy, zoom == "in", w, h))
        return "gesture"
    }

    /**
     * Scroll: the scrollable view's own scroll action for a page, else (or for
     * half a page) a swipe inside it, or inside the screen with none.
     */
    private suspend fun scroll(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): String {
        val direction = m.optString("direction", "down").lowercase()
        if (direction !in DIRECTIONS) throw LinkError.failed("Say which way to scroll: down, up, left or right")
        val half = m.optString("amount") == "half"
        val target = target(context, service, session, agent, m)
        val reading: AgentScreen.Reading
        val index: Int?
        when (target) {
            is Target.Element -> {
                reading = target.reading
                index = AgentTree.scrollable(reading.nodes, reading.kept, target.i)
            }
            is Target.Point -> {
                reading = AgentScreen.read(context, service, false, -1)
                index = AgentTree.scrollableAt(reading.nodes, reading.kept, target.x, target.y)
            }
            null -> {
                reading = AgentScreen.read(context, service, false, -1)
                index = AgentTree.scrollable(reading.nodes, reading.kept, null)
            }
        }
        ensureLive(session)
        val (w, h) = DevDisplay.size(service)
        if (index != null && !half) {
            val k = reading.kept[index]
            val handle = reading.handle(index)
            if (handle != null) {
                // The pointer gets to where a swipe would start; it only swipes once the list did scroll,
                // and the gesture below starts from the same spot if it didn't.
                val line = AgentTree.scrollSwipe(k.l, k.t, k.r, k.b, w, h, direction, half)
                led(session) { AgentPointer.over(line[0], line[1]) }
                if (scrollNode(handle, direction, k.r - k.l, k.b - k.t)) {
                    AgentPointer.swipe(line, SCROLL_MS, direction)
                    return "node"
                }
            }
        }
        val box = index?.let { reading.kept[it] }
        val swipe = when {
            box != null -> AgentTree.scrollSwipe(box.l, box.t, box.r, box.b, w, h, direction, half)
            target is Target.Point -> AgentTree.scrollSwipe(target.x - w / 4, target.y - h / 4, target.x + w / 4, target.y + h / 4, w, h, direction, half)
            else -> AgentTree.scrollSwipe(0, 0, w, h, w, h, direction, half)
        }
        val path = listOf(Px(swipe[0].toFloat(), swipe[1].toFloat()), Px(swipe[2].toFloat(), swipe[3].toFloat()))
        gesture(service, session, Plan.Drag(path, 0, SCROLL_MS), scroll = direction)
        return "gesture"
    }

    /**
     * The view's scroll action in [direction]: the one for that direction
     * where Android offers it; else forward or back, but only when the view's
     * shape fits the direction (a wide strip doesn't scroll down).
     */
    private fun scrollNode(handle: AccessibilityNodeInfo, direction: String, width: Int, height: Int): Boolean {
        runCatching { handle.refresh() }
        val wanted = when (direction) {
            "up" -> AccessibilityAction.ACTION_SCROLL_UP
            "left" -> AccessibilityAction.ACTION_SCROLL_LEFT
            "right" -> AccessibilityAction.ACTION_SCROLL_RIGHT
            else -> AccessibilityAction.ACTION_SCROLL_DOWN
        }.id
        val offered = runCatching { handle.actionList.map { it.id } }.getOrDefault(emptyList())
        if (wanted in offered) return runCatching { handle.performAction(wanted) }.getOrDefault(false)
        val directional = listOf(
            AccessibilityAction.ACTION_SCROLL_UP,
            AccessibilityAction.ACTION_SCROLL_DOWN,
            AccessibilityAction.ACTION_SCROLL_LEFT,
            AccessibilityAction.ACTION_SCROLL_RIGHT,
        ).map { it.id }
        // It says which ways it scrolls, and this isn't one: a swipe may reach a list inside or around it.
        if (offered.any { it in directional }) return false
        val vertical = direction == "up" || direction == "down"
        if (vertical && width > height * 2) return false
        if (!vertical && height > width) return false
        val forward = direction == "down" || direction == "right"
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return runCatching { handle.performAction(action) }.getOrDefault(false)
    }

    /** Input focus on a view: a text field also gets a click, so its keyboard shows. A point is a tap. */
    private suspend fun focus(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject): String {
        val target = target(context, service, session, agent, m) ?: throw LinkError.failed("Say what to focus: an element number, its text, or x and y")
        if (target is Target.Point) return press(context, service, session, agent, m, long = false)
        target as Target.Element
        ensureLive(session)
        val node = target.reading.node(target.i)
        led(session) { AgentPointer.tap(target.handle) }
        var ok = runCatching { target.handle.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }.getOrDefault(false)
        if (node.edit) ok = runCatching { target.handle.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false) || ok
        if (!ok) ok = runCatching { target.handle.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS) }.getOrDefault(false)
        if (!ok && node.edit) {
            val k = target.reading.kept[target.i]
            touch(service, session, k.cx, k.cy, long = false, pointed = true)
            return "gesture"
        }
        if (!ok) throw LinkError.failed("That element can't take focus")
        return "node"
    }

    /**
     * `intent`: a timer, an alarm, a link, a share, a search or a Settings
     * page started directly ([AgentDo.intent]). It settles as `open` does on
     * the app it went to, except for a timer or alarm set without showing.
     */
    private fun intent(context: Context, session: Session, m: JSONObject, front: String?): Acted {
        val spec = AgentIntentSpec.parse(m)
        val started = AgentDo.intent(context, spec) {
            ensureLive(session)
            // Opened by intent, not by a tap: the pointer flies a dotted arc there.
            AgentPointer.shortcut(window = !spec.quiet)
        }
        val to = JSONObject().put("to", JSONObject().put("pkg", started.pkg).put("app", started.app))
        if (spec.quiet) return Acted("intent", front, extra = to)
        val wantPkg = if (started.chooser) null else started.pkg
        return Acted("intent", front, capMs = OPEN_SETTLE_MS, wantPkg = wantPkg, extra = to)
    }

    /**
     * `intent` in a background run: started on its hidden display through the debugging lane ([DevDisplay.startIntentHere]).
     * A timer or alarm set without showing needs no screen, so it is set as on the phone.
     */
    private suspend fun hiddenIntent(context: Context, session: Session, m: JSONObject, front: String?): Acted {
        val spec = AgentIntentSpec.parse(m)
        if (spec.quiet) return intent(context, session, m, front)
        val (built, started) = AgentDo.resolved(context, spec)
        if (started.chooser) {
            throw LinkError.failed("Android would ask which app to use, which can't be answered on a hidden display. Say which app (pkg), or tap through it.")
        }
        ensureLive(session)
        DevDisplay.startIntentHere(context, built, started.pkg)
        val to = JSONObject().put("to", JSONObject().put("pkg", started.pkg).put("app", started.app))
        return Acted("intent", front, capMs = OPEN_SETTLE_MS, wantPkg = started.pkg, extra = to)
    }

    /**
     * `app_action`: one of an app's actions ([AgentAppActions]) started
     * directly. It settles as `open` does, on that app.
     */
    private fun appAction(context: Context, session: Session, m: JSONObject, front: String?): Acted {
        val started = AgentAppActions.start(context, m) {
            ensureLive(session)
            AgentPointer.shortcut()
        }
        val to = JSONObject().put("to", JSONObject().put("pkg", started.pkg).put("app", started.app))
        return Acted(AgentAppActions.ACTION, front, capMs = OPEN_SETTLE_MS, wantPkg = started.pkg, extra = to)
    }

    /**
     * `set`: a slider, field, picker or number wheel put at `value` in one
     * request. A view with a range takes the number directly; a text field
     * (not a picker's own) takes it as typed text; a picker or wheel is
     * stepped on the phone ([AgentDo.wheel]).
     */
    private suspend fun set(context: Context, service: PhoneControlService, session: Session, agent: String, m: JSONObject, front: String?): Acted {
        val value = m.optString("value").trim()
        if (value.isEmpty()) throw LinkError.failed("Say the value to set")
        if (value.length > MAX_VALUE) throw LinkError.failed("value is at most $MAX_VALUE characters")
        val target = target(context, service, session, agent, m)
            ?: throw LinkError.failed("Say what to set: an element number, its text, or x and y")
        val r: AgentScreen.Reading
        val i: Int
        when (target) {
            is Target.Element -> {
                r = target.reading
                i = target.i
            }
            is Target.Point -> {
                r = AgentScreen.read(context, service, false, -1)
                i = AgentTree.settableAt(r.nodes, r.kept, target.x, target.y)
                    ?: throw LinkError.failed("Nothing to set at ${target.x},${target.y}")
            }
        }
        fun handleOf(k: Int): AccessibilityNodeInfo? = if (target is Target.Element && k == i) target.handle else r.handle(k)
        fun answer(shown: String) = Acted("set", front, extra = JSONObject().put("value", shown))
        ensureLive(session, agent)
        val number = AgentPick.numberOnly(value)
        if (number != null) {
            AgentTree.ranged(r.nodes, r.kept, i)?.let { k ->
                val handle = handleOf(k)
                if (handle != null) {
                    // The pointer grips the thumb and slides it to the value.
                    if (AgentPointer.showing) led(session, agent) { AgentPointer.grab(handle, number) }
                    AgentDo.setProgress(handle, number)?.let { return answer(it) }
                }
            }
        }
        val picker = AgentTree.pickerFor(r.nodes, r.kept, i)
        val edit = AgentTree.editableIn(r.nodes, r.kept, i)
        // A picker's own text box takes its value only once it loses focus: the picker is stepped instead.
        if (edit != null && (picker == null || !AgentTree.within(r.kept, edit, picker))) {
            val field = handleOf(edit) ?: throw LinkError.failed(STALE)
            checkTyping(context, agent, field, value)
            ensureLive(session, agent)
            if (AgentPointer.showing) led(session, agent) { AgentPointer.type(field, value) }
            if (!setText(field, value)) throw LinkError.failed("This field didn't take the text. Use type instead.")
            runCatching { field.refresh() }
            return answer(AgentScreen.currentText(field))
        }
        val wheel = picker ?: AgentTree.scrollsAround(r.nodes, r.kept, i)
            ?: throw LinkError.failed("That isn't a slider, picker or text field. Tap or type instead.")
        val handle = handleOf(wheel) ?: throw LinkError.failed(STALE)
        if (AgentPointer.showing) led(session, agent) { AgentPointer.over(handle) }
        val node = r.node(wheel)
        val k = r.kept[wheel]
        val name = node.id?.let { "${node.cls} $it" } ?: node.cls
        val shown = AgentDo.wheel(handle, k.l, k.t, k.r, k.b, value, name, node.rng, live = { ensureLive(session, agent) }) { plan ->
            ensureLive(session, agent)
            gesture(service, session, plan)
        }
        return answer(shown)
    }

    // ---- sessions ending ------------------------------------------------------

    /**
     * Stop in the notification: that computer's agent sessions end at once.
     * Every call in flight ends as stopped; an agent that had none hears it on
     * its next call within [AgentRules.STOP_NOTICE_MS]. After that, calls start
     * a new session without asking.
     */
    fun stopFromPhone(context: Context, fingerprint: String) {
        synchronized(lock) {
            val agents = sessions.filterKeys { it.fingerprint == fingerprint }.values.flatMap { it.agents }.toSet()
            // Counted before the sessions go, so no call sees them gone without seeing the Stop.
            stops.stop(fingerprint, agents)
            sessions.keys.removeAll { it.fingerprint == fingerprint }
        }
        // Dev Mode stops pressing Install for this computer's apps (each waiting install checks its agent's session,
        // which just ended); other computers' installs go on. The Install screen stays the person's.
        if (BuildConfig.PHONE_SYNC_FULL) DevAutoConfirm.prune()
        // Its test display, and the app on it, go too.
        if (BuildConfig.PHONE_SYNC_FULL) DevDisplay.close(context, fingerprint)
        // A question waiting then ends as Stop, not as an ordinary Don't allow.
        asks.values.filter { it.connection.fingerprint == fingerprint }
            .forEach { it.answer.completeExceptionally(LinkError.denied(STOPPED)) }
        changed(context, fingerprint)
    }

    /** The session notification was swiped away while agents still work: it comes back. */
    fun showAgain(context: Context, fingerprint: String) {
        changed(context, fingerprint)
    }

    /** The computer went away. */
    internal fun onConnectionClosed(context: Context, connection: LinkConnection) {
        val had = synchronized(lock) { sessions.remove(connection) != null }
        // A run can't finish without its computer: its test display goes, unless another connection
        // of the same computer took over (a switch of routes), where the run goes on.
        if (BuildConfig.PHONE_SYNC_FULL && Link.readyConnections.none { it.fingerprint == connection.fingerprint }) {
            DevDisplay.close(context, connection.fingerprint)
        }
        asks.values.filter { it.connection === connection }.forEach { it.answer.complete(false) }
        if (had) changed(context, connection.fingerprint)
    }

    /** Control from computers went off, or its service went away: every agent stops. */
    internal fun endAll() {
        val fingerprints = synchronized(lock) {
            sessions.keys.map { it.fingerprint }.toSet().also { sessions.clear() }
        }
        asks.values.forEach { it.answer.complete(false) }
        val context = appContext ?: return
        if (BuildConfig.PHONE_SYNC_FULL) DevDisplay.close(context, null)
        fingerprints.forEach { changed(context, it) }
        if (fingerprints.isEmpty()) changed(context, null)
    }

    private const val IDLE_CHECK_MS = 30_000L

    private val idleCheck = object : Runnable {
        override fun run() {
            val context = appContext ?: return
            val now = SystemClock.uptimeMillis()
            val ended = synchronized(lock) {
                val gone = sessions.values.filter { now - it.lastUsed > IDLE_MS || it.connection.closed }
                gone.forEach { sessions.remove(it.connection) }
                gone.map { it.connection.fingerprint }.toSet()
            }
            ended.forEach { changed(context, it) }
            if (ended.isEmpty() && count > 0) main.postDelayed(this, IDLE_CHECK_MS)
        }
    }

    /**
     * After sessions changed: [fingerprint]'s notification names who is left
     * (or goes), the service listens to the screen only while agents work, the
     * screen is held on, and the idle check runs.
     */
    private fun changed(context: Context, fingerprint: String?) {
        appContext = context.applicationContext
        val (names, computer) = synchronized(lock) {
            count = sessions.values.sumOf { it.agents.size }
            val mine = sessions.values.filter { it.connection.fingerprint == fingerprint }
            mine.flatMap { it.agents }.distinct() to (mine.firstOrNull()?.connection?.peerName ?: "")
        }
        if (fingerprint != null) {
            if (names.isEmpty()) AgentNotices.cancelSession(context, fingerprint) else AgentNotices.showSession(context, fingerprint, computer, names)
        }
        val on = count > 0
        PhoneControlService.running?.refreshEvents()
        AgentPointer.agents(context, on)
        LinkControl.syncAwake()
        main.removeCallbacks(idleCheck)
        if (on) main.postDelayed(idleCheck, IDLE_CHECK_MS)
    }
}

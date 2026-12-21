package com.vkpdeveloper.ftw.link

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/**
 * Dev Mode's test displays (Settings > Labs > Dev Mode > Test display): a
 * screen of its own that CalmOS makes for each agent's test run, off the
 * phone's, where that run's app opens, so the person can go on using the phone
 * while agents test. One in all, or with Labs' Multi test display one per run,
 * up to [DevDisplayRules.MAX] at once; one package is tested in one run at a
 * time. `dev.display` opens a run's and closes it.
 *
 * What Android allows without root:
 * - CalmOS makes the display (public, its own content only) and draws it into
 *   an image it keeps, which is what screenshots of it show.
 * - Only the shell may open another app on a display an app made, so apps go
 *   on it through the debugging lane ([DevShell]) or the computer's USB cable
 *   (`am start --display`). With neither, a run stays on the phone's screen.
 * - While a computer's run uses it, that computer's agent requests act on it
 *   ([context]): reads walk its windows, gestures go to it (Android 11+), and
 *   Back goes to it through the lane. Home, recents and the shade belong to
 *   the phone's own screen and are refused there.
 * - Whether accessibility sees an app display's windows (and so the element
 *   list and gestures) is the phone's to say; [describe] reports what it saw.
 *   Without it, screenshots work and taps go through the lane's `input`.
 * - Android's keyboard doesn't show on a display an app made; it comes up on
 *   the phone's own screen. So while a field on a test display has the input
 *   focus, CalmOS keeps the phone's soft keyboard hidden ([followKeyboard]),
 *   and lets it back once a field on the phone's screen has it or the last
 *   test display closes. Typing needs no keyboard on screen: the service types
 *   as a keyboard of its own (Android 13+) or sets the text.
 *
 * Background runs ([BackgroundRules], Settings > Labs > Background runs) use
 * the same displays, of [Kind.HIDDEN]: an agent the person told to work in the
 * background gets one of its own and acts there in any app but payment apps.
 * They need only the debugging lane, not Dev Mode's test display or test apps.
 */
object DevDisplay {
    const val REQUEST = "dev.display"
    private const val NAME = "CalmOS test display"

    // Android's own numbers for flags it keeps from apps' docs; it may refuse them, and then they're left out.
    private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
    private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
    private const val BASE_FLAGS = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY

    /** A display no agent of its computer used for this long closes, so a run that was never finished doesn't hold it. */
    private const val IDLE_MS = 15 * 60_000L
    private const val LAUNCH_MS = 30_000L
    private const val KEY_MS = 10_000L
    private const val SEEN_MS = 6_000L
    private const val FRAME_MS = 1_500L
    /** Pictures each display's reader holds: the one kept for screenshots, one being drawn, one to spare. */
    private const val FRAMES = 3

    const val OFF = "The test display is off on the phone. The person can turn it on in Settings > Labs > Dev Mode > Test display."
    const val TOO_OLD = "The test display needs Android 11 or later."
    const val NEEDS_SHELL =
        "Android lets only the shell open an app on a display CalmOS makes, so the test display needs the USB cable from this computer or Dev Mode's debugging lane (Settings > Labs > Dev Mode, on Wi-Fi)."
    const val NO_TREE =
        "The phone doesn't list the test display's windows to CalmOS, so there is no element list there. Use screenshot, and tap or swipe with coords: \"screenshot\"."
    const val WANTED = "test_display"
    private const val OLD_COMPUTER = "CalmOS on the computer is too old for the test display: update it, or run on the phone's screen."
    private const val GONE =
        "This run's test display has closed (Stop on the phone, the setting going off, or no call for 15 minutes), so nothing was done. Call dev_finish, then dev_start again."
    private const val NOT_ON_IT = "Only test apps open on the test display. dev_install the app, or the person adds it under Settings > Labs > Dev Mode > Test apps."
    private const val KEYBOARD_ELSEWHERE =
        "The phone's keyboard is on a field on another display just now (another run tapped one), so nothing was typed. Tap your field again, then type."
    private const val PHONE_SCREEN = "That is on the phone's own screen, which the person may be using; this hidden display has none. Use open_app to bring the app back, or list_notifications for its notifications."

    /** What a display is for: a Dev Mode test run's test apps, or a background run in any app ([BackgroundRules]). */
    enum class Kind { TEST, HIDDEN }

    private class Shown(
        val app: Context,
        val owner: String,
        /** The agent whose Dev Mode run it is; the computer's other agents keep acting on the phone's screen. */
        val agent: String,
        val kind: Kind,
        val display: VirtualDisplay,
        val reader: ImageReader,
        val thread: HandlerThread,
        val w: Int,
        val h: Int,
        val dpi: Int,
        /** Whether Android removes the display's apps with it; else they'd move to the phone's screen, so they're stopped first. */
        val destroys: Boolean,
    ) {
        val id: Int get() = display.display.displayId
        /** When it opened, by the wall clock, for the runs a busy answer lists. */
        val since = System.currentTimeMillis()
        var held: Image? = null
        var frames = 0L
        @Volatile var lastUsed = SystemClock.uptimeMillis()
        @Volatile var pkg: String? = null
        /** The app it held before an open of another one here; still its own until that launch ends. Under [opening]. */
        @Volatile var leaving: String? = null
    }

    private val lock = Any()
    /** One open at a time, so two runs asking at once can't both take the last free display or the same app. */
    private val opening = Mutex()
    /** Closed displays' apps still being stopped; a launch of the same app waits for them. */
    private val stopping = PendingStops()
    /** Every run's test display, oldest first. Replaced whole under [lock], so readers need no lock. */
    @Volatile private var shown: List<Shown> = emptyList()

    /** Whether any run has a test display open now. */
    val anyOpen: Boolean get() = shown.isNotEmpty()

    /**
     * A background run's display that was moved onto the person's screen ([show]), by its agent ([key]): that
     * agent's calls still naming it act on the phone's screen, where its app now is.
     */
    private val moved = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun key(owner: String, agent: String): String = owner + "\u0000" + agent

    private fun byId(id: Int): Shown? = shown.firstOrNull { it.id == id }

    private fun of(owner: String, agent: String): Shown? = shown.firstOrNull { it.owner == owner && it.agent == agent }

    private fun idle(s: Shown, now: Long = SystemClock.uptimeMillis()): Boolean = now - s.lastUsed >= IDLE_MS
    private val target = ThreadLocal<Int?>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.R)
    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun enabled(context: Context): Boolean = DevMode.enabled(context) && Prefs(context).devDisplay

    /** How many test displays may be open at once (Settings > Labs > Dev Mode > Multi test display). */
    fun max(context: Context): Int = DevDisplayRules.max(Prefs(context).devMultiDisplay)

    /** Roughly how much memory one test display's frames take, in MB: [FRAMES] pictures the size of the phone's screen. */
    fun memoryMb(context: Context): Int {
        val (w, h) = upright(context)
        return ((w.toLong() * h * 4 * FRAMES) / (1024 * 1024)).toInt()
    }

    /** The phone's screen size held upright, which each test display takes. */
    private fun upright(context: Context): Pair<Int, Int> {
        val metrics = DisplayMetrics()
        val real = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION")
        real.getRealMetrics(metrics)
        return minOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(320) to maxOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(480)
    }

    /** Where the test display stands for agents: off, unsupported, ready (through the lane) or needs_shell (the cable only). */
    fun state(context: Context): Pair<String, String> = when {
        !enabled(context) -> "off" to OFF
        !supported() -> "unsupported" to TOO_OLD
        DevShell.usable(context) -> "ready" to "Apps open on it through the debugging lane."
        else -> "needs_shell" to NEEDS_SHELL
    }

    /**
     * For `dev.status`: the option, how many displays may be open, and every run's display now
     * (`runs`); `open` is the asking computer's first, else any, for computers from before several.
     */
    fun status(context: Context, fingerprint: String): JSONObject {
        val (state, why) = state(context)
        val json = JSONObject().put("state", state).put("why", why).put("max", max(context))
        // Background runs aren't Dev Mode runs: dev_status lists test runs only, and dev_start is told of a background run holding its app when it opens.
        val all = shown.filter { it.kind == Kind.TEST }
        val now = SystemClock.uptimeMillis()
        val runs = JSONArray()
        for (s in all) {
            runs.put(
                JSONObject()
                    .put("id", s.id)
                    .put("pkg", s.pkg ?: JSONObject.NULL)
                    .put("label", s.pkg?.let { DevMode.labelOf(context, it) } ?: JSONObject.NULL)
                    .also { run -> s.pkg?.let { DevMode.versionOf(context, it) }?.let { (name, code) -> run.put("versionName", name).put("versionCode", code) } }
                    .put("agent", agentName(s.agent))
                    .put("mine", s.owner == fingerprint)
                    .put("since", s.since)
                    .put("idle", idle(s, now)),
            )
        }
        json.put("runs", runs)
        (all.firstOrNull { it.owner == fingerprint } ?: all.firstOrNull())?.let {
            json.put("open", JSONObject().put("id", it.id).put("pkg", it.pkg ?: JSONObject.NULL).put("mine", it.owner == fingerprint))
        }
        return json
    }

    /** The agent's name, without the computer's key for it ([who]). */
    private fun agentName(agent: String): String = agent.substringBefore('\n')

    // ---- agent requests on it ---------------------------------------------------

    /**
     * The display a request acts on. The computer names the test display ([wanted], the
     * request's `test_display`) only on calls made inside its agent's Dev Mode run, between
     * dev_start and dev_finish; every other request acts on the phone's screen. A named
     * display that isn't this agent's open one (closed after Stop, a long pause or the
     * setting going off) is refused, so a run's call never lands on the person's screen.
     */
    fun targetFor(fingerprint: String, agent: String, wanted: Int?, hidden: Boolean = false): Int {
        if (wanted == null) return Display.DEFAULT_DISPLAY
        // A background run moved onto the person's screen goes on there.
        if (moved[key(fingerprint, agent)] == wanted) return Display.DEFAULT_DISPLAY
        val s = byId(wanted)?.takeIf { it.owner == fingerprint && it.agent == agent }
            ?: throw LinkError.failed(if (hidden) BackgroundRules.GONE else GONE)
        s.lastUsed = SystemClock.uptimeMillis()
        return s.id
    }

    /** Coroutine context that points the agent code a request runs ([LinkAgent], [AgentWait]) at its display ([targetFor]). */
    fun context(fingerprint: String, agent: String, wanted: Int?, hidden: Boolean = false): CoroutineContext {
        val id = targetFor(fingerprint, agent, wanted, hidden)
        // A run's tap or open may focus a field there, whose keyboard would flash up on the phone's screen.
        if (id != Display.DEFAULT_DISPLAY) {
            hideKeyboardAhead()
            stepped[id] = SystemClock.uptimeMillis()
        }
        return target.asContextElement(id)
    }

    /** The request field a computer sets beside [WANTED] when the display named is a background run's. */
    const val HIDDEN = "hidden"

    /** Called as a request on a test display ends, so what opens on the phone's screen just after it is put down to it ([steppedLately]). */
    fun stepEnded() {
        val id = current()
        if (id != Display.DEFAULT_DISPLAY) stepped[id] = SystemClock.uptimeMillis()
    }

    /** When a request on each test display last began or ended. */
    private val stepped = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    /** Whether a request acted on test display [id] in the last [ms], so a new screen on the phone's own display likely came from it. */
    fun steppedLately(id: Int, ms: Long): Boolean = stepped[id]?.let { SystemClock.uptimeMillis() - it < ms } == true

    /** The request field with the computer's own key for the agent: two agents can share a name, never a key. */
    const val AGENT_KEY = "agent_key"

    /** The request field a computer that names the test display on its run's calls sends when it opens one. */
    const val TARGETS = "targets"

    /**
     * Which agent a request is from, for the test display: its name and the computer's own
     * key for it ([AGENT_KEY]), so two agents with the same name never share a run's display.
     */
    fun who(agent: String?, m: JSONObject): String = AgentRules.name(agent) + "\n" + m.optString(AGENT_KEY)

    /** The test display a request names, if any ([targetFor]). */
    fun wanted(m: JSONObject): Int? = if (m.has(WANTED)) m.optInt(WANTED, -1).takeIf { it > Display.DEFAULT_DISPLAY } ?: -1 else null

    /**
     * Whether [pkg] may be acted on on the test display: a test app, or one of Android's own
     * screens a test app brings up (a permission prompt, the installer, a Google sign-in sheet),
     * which are system apps with no icon of their own. Another app opened there is refused.
     */
    fun allowedThere(context: Context, pkg: String): Boolean {
        // A background run may use any app; payment apps and locked apps are refused for every run ([AgentScreen.ensureAllowedApp]).
        if (hiddenHere) return true
        if (pkg in Prefs(context).devApps) return true
        val pm = context.packageManager
        val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return false
        if (info.flags and ApplicationInfo.FLAG_SYSTEM == 0) return false
        return pm.getLaunchIntentForPackage(pkg) == null
    }

    /** Refuses [pkg] on the test display when it isn't a test app ([allowedThere]). */
    fun ensureAllowedThere(context: Context, pkg: String) {
        if (onTestDisplay && pkg.isNotEmpty() && !allowedThere(context, pkg)) {
            throw LinkError.denied("${DevMode.labelOf(context, pkg)} isn't a test app, and the test display is only for test apps. Press Back to return to the test app, or call dev_finish.")
        }
    }

    /** The display the request running on this thread acts on. */
    fun current(): Int = target.get() ?: Display.DEFAULT_DISPLAY

    val onTestDisplay: Boolean get() = current() != Display.DEFAULT_DISPLAY

    /** Whether the request running on this thread acts on a background run's hidden display. */
    val hiddenHere: Boolean get() = onTestDisplay && byId(current())?.kind == Kind.HIDDEN

    /** The background run's display the request running on this thread acts on, if any. */
    fun hiddenId(): Int? = current().takeIf { hiddenHere }

    /** The windows a read walks: the phone's, or the test display's. */
    fun windows(service: AccessibilityService): List<AccessibilityWindowInfo> {
        val id = current()
        if (id == Display.DEFAULT_DISPLAY || !supported()) return runCatching { service.windows }.getOrNull().orEmpty()
        return windowsOn(service, id)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun windowsOn(service: AccessibilityService, id: Int): List<AccessibilityWindowInfo> {
        val all = runCatching { service.windowsOnAllDisplays }.getOrNull() ?: return emptyList()
        for (i in 0 until all.size()) if (all.keyAt(i) != id) all.valueAt(i).forEach { it.release() }
        return all.get(id).orEmpty()
    }

    /** The root of the window in front: the phone's active window, or the test display's top app window. */
    fun activeRoot(service: AccessibilityService): AccessibilityNodeInfo? {
        if (!onTestDisplay) return runCatching { service.rootInActiveWindow }.getOrNull()
        val windows = windows(service)
        try {
            val front = windows.firstOrNull { it.isActive }
                ?: windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }
            return front?.let { runCatching { it.root }.getOrNull() }
        } finally {
            windows.forEach { it.release() }
        }
    }

    /** The field with input focus, on the display requests act on. */
    fun focusedInput(service: AccessibilityService): AccessibilityNodeInfo? {
        if (!onTestDisplay) return runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        val windows = windows(service)
        try {
            for (window in windows) {
                val root = runCatching { window.root }.getOrNull() ?: continue
                val focus = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
                root.release()
                if (focus != null) return focus
            }
            return null
        } finally {
            windows.forEach { it.release() }
        }
    }

    /**
     * Throws when keys sent now would land in a field on another display than the one requests act on, which another
     * run's tap can move the keyboard to. Only while a test display is open; the phone's own use is as before.
     */
    fun checkKeyboard(service: AccessibilityService) {
        if (!anyOpen) return
        if (!DevDisplayRules.keysLandOn(current(), inputFocusDisplay(service))) throw LinkError.busy(KEYBOARD_ELSEWHERE)
    }

    /** The display of the field with input focus, whichever display it is on; null when none or before Android 11. */
    private fun inputFocusDisplay(service: AccessibilityService): Int? {
        if (!supported()) return null
        val focus = runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return null
        return try {
            runCatching { focus.window }.getOrNull()?.let { w -> runCatching { w.displayId }.getOrNull().also { w.release() } }
        } finally {
            focus.release()
        }
    }

    // ---- the phone's keyboard -----------------------------------------------------

    /** What may mean the input focus moved to another display; listened to while [watchesKeyboard]. */
    const val KEYBOARD_EVENTS = AccessibilityEvent.TYPE_VIEW_FOCUSED or AccessibilityEvent.TYPE_WINDOWS_CHANGED

    private val keyboardLock = Any()
    private val keyboardCheck = AtomicBoolean(false)

    /** Whether CalmOS has asked Android to keep the phone's soft keyboard hidden, for a field on a test display. */
    @Volatile private var keyboardHidden = false

    /** Whether the service follows the input focus for the keyboard: while a test display is open or the keyboard is hidden. */
    val watchesKeyboard: Boolean get() = anyOpen || keyboardHidden

    /** Before a run's request on its test display: hides the keyboard, unless a field on the phone's screen has it. */
    private fun hideKeyboardAhead() {
        val service = PhoneControlService.running ?: return
        synchronized(keyboardLock) {
            // Under the lock, so a release that's letting the keyboard back can't do it after this run hid it.
            if (keyboardHidden) return
            // Stop may have closed the last display meanwhile and let the keyboard back.
            if (anyOpen && DevDisplayRules.hideAhead(inputFocusDisplay(service))) setKeyboardHidden(service, true)
        }
    }

    /** The input focus may have moved (a focus event, a new field): the keyboard follows it ([followKeyboard]), once per burst. */
    fun keyboardMoved(service: AccessibilityService) {
        if (!watchesKeyboard || !keyboardCheck.compareAndSet(false, true)) return
        Link.scope.launch {
            keyboardCheck.set(false)
            followKeyboard(service)
        }
    }

    /** Hidden while a field on a test display has the input focus; back once one on the phone's screen has it, or none is open. */
    private fun followKeyboard(service: AccessibilityService) = synchronized(keyboardLock) {
        setKeyboardHidden(service, DevDisplayRules.keyboardHidden(anyOpen, inputFocusDisplay(service), keyboardHidden))
    }

    private fun setKeyboardHidden(service: AccessibilityService?, hide: Boolean) {
        synchronized(keyboardLock) {
            if (keyboardHidden == hide) return
            val s = service ?: PhoneControlService.running
            val mode = if (hide) AccessibilityService.SHOW_MODE_HIDDEN else AccessibilityService.SHOW_MODE_AUTO
            val done = s != null && runCatching { s.softKeyboardController.setShowMode(mode) }.getOrDefault(false)
            // Letting it back counts either way: Android drops the mode with the service that set it.
            keyboardHidden = hide && done
        }
        refreshEvents()
    }

    /** On the main thread, as every other caller does, so an older event mask can't be set after a newer one. */
    private fun refreshEvents() {
        main.post { PhoneControlService.running?.refreshEvents() }
    }

    /** The service went: Android let the keyboard back with it. */
    fun keyboardServiceGone() {
        keyboardHidden = false
    }

    /** The test display, when requests act on it, has no window marked active: its top app window counts as the one in front. */
    internal fun markFront(facts: List<AgentWindow>): List<AgentWindow> {
        if (!onTestDisplay || facts.any { it.active }) return facts
        val top = facts.indices.filter { facts[it].kind == AgentWindow.Kind.APP }.maxByOrNull { facts[it].layer } ?: return facts
        return facts.mapIndexed { i, w -> if (i == top) w.copy(active = true) else w }
    }

    /** The size of the display requests act on. */
    fun size(service: PhoneControlService): Pair<Int, Int> {
        if (!onTestDisplay) return service.screenSize()
        val s = byId(current()) ?: return service.screenSize()
        return s.w to s.h
    }

    /** Points a gesture at [display] (Android 11+); the phone's screen needs nothing. */
    fun aim(builder: GestureDescription.Builder, display: Int): GestureDescription.Builder {
        if (display != Display.DEFAULT_DISPLAY && supported()) builder.setDisplayId(display)
        return builder
    }

    /** A gesture the service couldn't play on the test display, played through the lane's `input` instead; false without the lane. */
    suspend fun inputGesture(context: Context, plan: LinkControl.Plan): Boolean {
        val id = current()
        if (id == Display.DEFAULT_DISPLAY || !DevShell.usable(context)) return false
        val argv = when (plan) {
            is LinkControl.Plan.Press -> {
                val x = plan.at.x.toInt().toString()
                val y = plan.at.y.toInt().toString()
                if (plan.ms >= 500) listOf("input", "-d", "$id", "swipe", x, y, x, y, "${plan.ms}") else listOf("input", "-d", "$id", "tap", x, y)
            }
            is LinkControl.Plan.Drag -> {
                val a = plan.path.first()
                val b = plan.path.last()
                listOf("input", "-d", "$id", "swipe", "${a.x.toInt()}", "${a.y.toInt()}", "${b.x.toInt()}", "${b.y.toInt()}", "${(plan.holdMs + plan.moveMs).coerceAtLeast(1)}")
            }
            // `input` has one finger: no pinch through the lane.
            is LinkControl.Plan.Pinch -> return false
        }
        return runCatching { DevShell.own(context, argv, KEY_MS).optInt("code", 0) == 0 }.getOrDefault(false)
    }

    /**
     * `nav` on the test display: Back through the lane only, since Android's own Back
     * can reach the app the person is using; the rest is the phone's.
     */
    suspend fun nav(context: Context, service: PhoneControlService, nav: String): String {
        when (nav) {
            "back" -> {
                val id = current()
                if (DevShell.usable(context)) {
                    val out = runCatching { DevShell.own(context, listOf("input", "-d", "$id", "keyevent", "4"), KEY_MS) }.getOrNull()
                    if (out != null && out.optInt("code", 0) == 0) return "system"
                }
                throw LinkError.failed(
                    "Back on the test display needs Dev Mode's debugging lane, or over the USB cable: adb shell input -d $id keyevent 4. Or tap the app's own back arrow.",
                )
            }
            "volume_up", "volume_down" -> {
                if (!service.nav(nav)) throw LinkError.unsupported("This phone can't do that")
                return "system"
            }
            else -> throw LinkError.failed(PHONE_SCREEN)
        }
    }

    /** Opens test app [pkg] on the test display requests act on now, through the lane; for `agent.open` there. */
    suspend fun openHere(context: Context, pkg: String, fresh: Boolean) {
        val s = byId(current()) ?: throw LinkError.failed("The test display has closed. Call dev_start again.")
        if (s.kind == Kind.HIDDEN) return openHidden(context, s, pkg, fresh)
        if (pkg !in Prefs(context).devApps) throw LinkError.denied(NOT_ON_IT)
        if (!DevShell.usable(context)) throw LinkError.failed("Opening an app on the test display needs the debugging lane. dev_start opens it again over the USB cable when there is one.")
        // Another run's app stays its own: a fresh open would stop it.
        val before = opening.withLock {
            val now = SystemClock.uptimeMillis()
            val others = shown.filter { it !== s }
            DevDisplayRules.taken(
                pkg,
                others.map { slot(context, it, s.owner) },
                idle = { slot -> others.firstOrNull { it.id == slot.id }?.let { idle(it, now) } ?: true },
                nowMs = System.currentTimeMillis(),
            )?.let { throw LinkError.busy(it) }
            closeIdleHolding(context, pkg, s)
            // Both apps stay claimed until the launch ends, so no other display opens either one meanwhile.
            s.pkg.also {
                s.leaving = it?.takeIf { p -> p != pkg }
                s.pkg = pkg
            }
        }
        var opened = false
        try {
            startOn(context, s, pkg, fresh)
            opened = true
        } finally {
            withContext(NonCancellable) {
                opening.withLock {
                    if (!opened && s.pkg == pkg) s.pkg = before
                    s.leaving = null
                }
            }
        }
    }

    /** The test display's id while one of [computer]'s runs has it open on [pkg], for [DevWatch]. */
    fun openFor(computer: String, pkg: String): Int? = shown.firstOrNull { it.owner == computer && it.pkg == pkg }?.id

    /** Whether [pkg] has a window on [display]; null when the phone doesn't list that display's windows. */
    fun hasApp(service: AccessibilityService, display: Int, pkg: String): Boolean? {
        if (!supported()) return null
        val windows = windowsOn(service, display)
        if (windows.isEmpty()) return null
        try {
            return windows.any { w ->
                val root = runCatching { w.root }.getOrNull()
                (root?.packageName?.toString() == pkg).also { root?.release() }
            }
        } finally {
            windows.forEach { it.release() }
        }
    }

    /** The roots of the windows of every display (the phone's alone before Android 11). */
    fun allRoots(service: AccessibilityService): List<AccessibilityNodeInfo> {
        if (!supported()) return runCatching { service.windows.mapNotNull { it.root } }.getOrDefault(emptyList())
        val all = runCatching { service.windowsOnAllDisplays }.getOrNull() ?: return emptyList()
        val roots = ArrayList<AccessibilityNodeInfo>()
        for (i in 0 until all.size()) all.valueAt(i).forEach { w ->
            runCatching { w.root }.getOrNull()?.let { roots += it }
            w.release()
        }
        return roots
    }

    // ---- screenshots ------------------------------------------------------------

    /** The test display as it was last drawn, waiting a moment for a first frame; null when it hasn't drawn. */
    suspend fun frame(): Bitmap? {
        val s = byId(current()) ?: return null
        val until = SystemClock.uptimeMillis() + FRAME_MS
        while (true) {
            copy(s)?.let { return it }
            if (SystemClock.uptimeMillis() >= until) return null
            delay(100)
        }
    }

    /** Whether [bitmap] is all but black ([BackgroundRules.allDark]), by a grid of samples. */
    fun looksBlank(bitmap: Bitmap): Boolean {
        val n = 12
        val pixels = IntArray(n * n) { i ->
            val x = ((i % n) * 2 + 1) * bitmap.width / (n * 2)
            val y = ((i / n) * 2 + 1) * bitmap.height / (n * 2)
            bitmap.getPixel(x.coerceIn(0, bitmap.width - 1), y.coerceIn(0, bitmap.height - 1))
        }
        return BackgroundRules.allDark(pixels)
    }

    private fun copy(s: Shown): Bitmap? = synchronized(s) {
        val image = s.held ?: return null
        val plane = image.planes[0]
        val stride = plane.rowStride / plane.pixelStride
        val full = Bitmap.createBitmap(stride, image.height, Bitmap.Config.ARGB_8888)
        val buffer = plane.buffer
        buffer.rewind()
        // Some phones leave the last row's padding off the buffer, which copyPixelsFromBuffer won't take.
        val needed = stride * image.height * 4
        val source = if (buffer.remaining() >= needed) buffer else ByteBuffer.allocate(needed).put(buffer).also { it.rewind() }
        full.copyPixelsFromBuffer(source)
        if (stride == image.width) return full
        Bitmap.createBitmap(full, 0, 0, image.width, image.height).also { full.recycle() }
    }

    // ---- dev.display --------------------------------------------------------------

    /**
     * `dev.display` for the computer [fingerprint]: `op` open (makes the display if
     * needed and opens test app `pkg` on it through the lane when it is up),
     * check (whether `pkg` shows there and accessibility sees it) or close.
     */
    suspend fun handle(context: Context, fingerprint: String, agent: String, m: JSONObject): JSONObject {
        val app = context.applicationContext
        return when (m.optString("op")) {
            "open" -> {
                // A computer from before runs named their display would send the run's taps to the person's screen.
                if (!m.optBoolean(TARGETS)) throw LinkError.unsupported(OLD_COMPUTER)
                open(app, fingerprint, agent, m.optString("pkg").trim(), m.optBoolean("fresh", true), m.optBoolean("launch", true))
            }
            "check" -> {
                val s = of(fingerprint, agent) ?: throw LinkError.failed("No test display is open for this agent")
                describe(s, m.optString("pkg").trim())
            }
            "close" -> {
                close(app, fingerprint, agent)
                JSONObject()
            }
            else -> throw LinkError.unsupported()
        }
    }

    private suspend fun open(context: Context, fingerprint: String, agent: String, pkg: String, fresh: Boolean, launch: Boolean): JSONObject {
        if (!enabled(context)) throw LinkError.denied(OFF)
        if (!supported()) throw LinkError.unsupported(TOO_OLD)
        if (!DevShellPolicy.isPackage(pkg)) throw LinkError.failed("Give a package name")
        if (pkg !in Prefs(context).devApps) throw LinkError.denied(NOT_ON_IT)
        AgentScreen.ensureAllowedApp(context, pkg)
        val component = launcherOf(context, pkg)
        val s = opening.withLock {
            val now = SystemClock.uptimeMillis()
            val all = shown
            val own = of(fingerprint, agent)
            if (own != null && own.kind == Kind.HIDDEN) throw LinkError.busy(BackgroundRules.HAS_BACKGROUND)
            val slots = all.associateWith { slot(context, it, fingerprint) }
            // A background run holding this app keeps it; background runs don't count toward Dev Mode's own limit.
            DevDisplayRules.taken(
                pkg,
                all.filter { it.kind == Kind.HIDDEN }.map { slots.getValue(it) },
                idle = { slot -> all.firstOrNull { it.id == slot.id }?.let { idle(it, now) } ?: true },
                nowMs = System.currentTimeMillis(),
            )?.let { throw LinkError.busy(it) }
            val decision = DevDisplayRules.decide(
                pkg,
                own?.let { slots.getValue(it) },
                all.filter { it !== own && it.kind == Kind.TEST }.map { slots.getValue(it) },
                idle = { slot -> all.firstOrNull { it.id == slot.id }?.let { idle(it, now) } ?: true },
                nowMs = System.currentTimeMillis(),
                max = max(context),
            )
            if (decision is DevDisplayRules.Decision.Busy) throw LinkError.busy(decision.message)
            closeIdleHolding(context, pkg, own)
            when (decision) {
                is DevDisplayRules.Decision.Busy -> throw LinkError.busy(decision.message)
                is DevDisplayRules.Decision.Reuse -> own!!
                is DevDisplayRules.Decision.Make -> {
                    // A run that made no call for a while was dropped; its display makes room.
                    for (id in decision.closeIdle) all.firstOrNull { it.id == id }?.let { closeShown(context, it) }
                    make(context, fingerprint, agent, Kind.TEST)
                }
            }.also {
                it.lastUsed = SystemClock.uptimeMillis()
                // The app it held stays its own until this launch ends, so no other display opens it meanwhile.
                it.leaving = it.pkg?.takeIf { p -> p != pkg }
                it.pkg = pkg
            }
        }
        try {
            return launchOn(context, s, pkg, fresh, launch, component)
        } finally {
            withContext(NonCancellable) { opening.withLock { s.leaving = null } }
        }
    }

    private suspend fun launchOn(context: Context, s: Shown, pkg: String, fresh: Boolean, launch: Boolean, component: ComponentName): JSONObject {
        val reply = JSONObject()
            .put("id", s.id)
            .put("w", s.w)
            .put("h", s.h)
            .put("dpi", s.dpi)
            .put("component", component.flattenToString())
        if (!launch) return reply.put("launched", false)
        if (!DevShell.usable(context)) return reply.put("launched", false).put("why", NEEDS_SHELL)
        try {
            startOn(context, s, pkg, fresh)
        } catch (e: LinkError) {
            return reply.put("launched", false).put("why", e.message)
        }
        reply.put("launched", true).put("how", "lane")
        describe(s, pkg).let { seen -> for (key in seen.keys()) reply.put(key, seen.get(key)) }
        return reply
    }

    private fun slot(context: Context, s: Shown, fingerprint: String): DevDisplayRules.Slot {
        val version = s.pkg?.let { DevMode.versionOf(context, it) }
        return DevDisplayRules.Slot(
            s.id, s.pkg, s.pkg?.let { DevMode.labelOf(context, it) }, agentName(s.agent), s.owner == fingerprint, s.since,
            DevDisplayRules.version(version?.first, version?.second), s.leaving, hidden = s.kind == Kind.HIDDEN,
        )
    }

    // The hidden flags are Android's own numbers, which its flag list doesn't name.
    @SuppressLint("WrongConstant")
    private fun make(context: Context, fingerprint: String, agent: String, kind: Kind): Shown {
        val metrics = DisplayMetrics()
        val real = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION")
        real.getRealMetrics(metrics)
        // Upright, as the phone's own screen is held most of the time.
        val (w, h) = upright(context)
        val dpi = metrics.densityDpi
        val thread = HandlerThread(NAME).apply { start() }
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, FRAMES)
        val manager = context.getSystemService(DisplayManager::class.java)
        var destroys = true
        var display: VirtualDisplay? = try {
            manager.createVirtualDisplay(NAME, w, h, dpi, reader.surface, BASE_FLAGS or FLAG_SUPPORTS_TOUCH or FLAG_DESTROY_CONTENT_ON_REMOVAL)
        } catch (e: SecurityException) {
            null
        }
        // A background run's display must take its apps' screens with it: else they'd land on the person's screen at its end.
        if (display == null && kind == Kind.HIDDEN) {
            reader.close()
            thread.quitSafely()
            throw LinkError.failed(BackgroundRules.NO_DESTROY)
        }
        if (display == null) {
            destroys = false
            display = try {
                manager.createVirtualDisplay(NAME, w, h, dpi, reader.surface, BASE_FLAGS)
            } catch (e: SecurityException) {
                null
            }
        }
        if (display == null) {
            reader.close()
            thread.quitSafely()
            throw LinkError.failed("Android wouldn't make the test display on this phone")
        }
        val s = Shown(context.applicationContext, fingerprint, agent, kind, display, reader, thread, w, h, dpi, destroys)
        reader.setOnImageAvailableListener({ r ->
            // The newest frame is kept, the one before it let go, so screenshots never wait and never copy frames nobody asks for.
            val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            synchronized(s) {
                if (shown.none { it === s }) {
                    image.close()
                    return@synchronized
                }
                s.held?.close()
                s.held = image
                s.frames++
            }
        }, Handler(thread.looper))
        synchronized(lock) { shown = shown + s }
        refreshEvents()
        main.removeCallbacks(idleCheck)
        main.postDelayed(idleCheck, IDLE_CHECK_MS)
        return s
    }

    private suspend fun startOn(context: Context, s: Shown, pkg: String, fresh: Boolean) {
        if (pkg !in Prefs(context).devApps) throw LinkError.denied(NOT_ON_IT)
        // A display that closed with this app on it may still be stopping it: that stop would end this run.
        stopping.await(pkg)
        // The app may focus a field as it opens, whose keyboard would come up on the phone's screen.
        hideKeyboardAhead()
        val component = launcherOf(context, pkg)
        val argv = buildList {
            addAll(listOf("am", "start", "--display", "${s.id}", "-W"))
            if (fresh) add("-S")
            addAll(listOf("-n", component.flattenToString()))
        }
        val out = DevShell.own(context, argv, LAUNCH_MS)
        val text = out.optString("out")
        if (Regex("^(Error|Exception|java\\.lang\\.)", RegexOption.MULTILINE).containsMatchIn(text)) {
            throw LinkError.failed("Android wouldn't open $pkg on the test display: ${text.lineSequence().firstOrNull { it.startsWith("Error") || it.contains("Exception") }?.trim()?.take(300)}")
        }
        s.pkg = pkg
        s.lastUsed = SystemClock.uptimeMillis()
    }

    /** Whether [pkg] shows on the display, whether accessibility lists the display's windows, and whether it has drawn. */
    private suspend fun describe(s: Shown, pkg: String): JSONObject {
        val until = SystemClock.uptimeMillis() + SEEN_MS
        var listed = false
        var there = false
        while (true) {
            val service = PhoneControlService.running
            if (service != null && supported()) {
                val windows = windowsOn(service, s.id)
                listed = windows.isNotEmpty()
                there = windows.any { w ->
                    val root = runCatching { w.root }.getOrNull()
                    (root?.packageName?.toString() == pkg).also { root?.release() }
                }
                windows.forEach { it.release() }
            }
            if (there || SystemClock.uptimeMillis() >= until) break
            delay(250)
        }
        val drawn = synchronized(s) { s.frames > 0 }
        return JSONObject().put("tree", listed).put("shown", there).put("drawn", drawn)
    }

    private fun launcherOf(context: Context, pkg: String): ComponentName {
        val launcher = context.getSystemService(LauncherApps::class.java)
        return launcher.getActivityList(pkg, Process.myUserHandle()).firstOrNull()?.componentName
            ?: throw LinkError.notFound("$pkg has no screen to open")
    }

    // ---- background runs ([BackgroundRules]) ------------------------------------------

    /** Settings > Labs > Background runs, in a build that has them. */
    fun backgroundOn(context: Context): Boolean = BuildConfig.PHONE_SYNC_FULL && Prefs(context).backgroundRuns

    /** Why a background run can't be had now, or null. */
    private fun backgroundRefusal(context: Context): String? {
        val (lane, why) = DevShell.state(context)
        return BackgroundRules.refusal(BuildConfig.PHONE_SYNC_FULL, Prefs(context).backgroundRuns, Build.VERSION.SDK_INT, lane, why)
    }

    /**
     * `agent.hidden` for [agent] of the computer [fingerprint]: `op` open (this agent's hidden display, made or kept;
     * apps open there with agent.open), show (its app moves onto the person's screen and the run ends there),
     * close (the display goes, and its app's screen with it; the app itself keeps running) or status.
     */
    suspend fun hidden(context: Context, service: PhoneControlService, fingerprint: String, agent: String, m: JSONObject): JSONObject {
        val app = context.applicationContext
        return when (m.optString("op")) {
            "open" -> openBackground(app, fingerprint, agent)
            "show" -> {
                val s = of(fingerprint, agent)?.takeIf { it.kind == Kind.HIDDEN }
                    ?: if (moved.containsKey(key(fingerprint, agent))) return JSONObject().put("moved", true) else throw LinkError.failed(BackgroundRules.GONE)
                val pkg = s.pkg ?: throw LinkError.failed(BackgroundRules.NO_APP)
                showOn(app, service, s, pkg)
            }
            "close" -> {
                of(fingerprint, agent)?.takeIf { it.kind == Kind.HIDDEN }?.let { closeShown(app, it) }
                moved.remove(key(fingerprint, agent))
                JSONObject()
            }
            "status" -> {
                val s = of(fingerprint, agent)?.takeIf { it.kind == Kind.HIDDEN }
                JSONObject()
                    .put("open", s != null)
                    .put("id", s?.id ?: JSONObject.NULL)
                    .put("pkg", s?.pkg ?: JSONObject.NULL)
                    .put("moved", s == null && moved.containsKey(key(fingerprint, agent)))
                    .put("why", backgroundRefusal(app) ?: JSONObject.NULL)
            }
            else -> throw LinkError.unsupported()
        }
    }

    private suspend fun openBackground(context: Context, fingerprint: String, agent: String): JSONObject {
        backgroundRefusal(context)?.let { throw LinkError.denied(it) }
        if (!supported()) throw LinkError.unsupported(BackgroundRules.TOO_OLD)
        val s = opening.withLock {
            val now = SystemClock.uptimeMillis()
            val all = shown
            val own = of(fingerprint, agent)
            if (own != null && own.kind == Kind.TEST) throw LinkError.busy(BackgroundRules.IN_DEV_RUN)
            val slots = all.associateWith { slot(context, it, fingerprint) }
            val decision = BackgroundRules.decide(
                own?.let { slots.getValue(it) },
                all.filter { it !== own }.map { slots.getValue(it) },
                idle = { slot -> all.firstOrNull { it.id == slot.id }?.let { idle(it, now) } ?: true },
                nowMs = System.currentTimeMillis(),
            )
            when (decision) {
                is DevDisplayRules.Decision.Busy -> throw LinkError.busy(decision.message)
                is DevDisplayRules.Decision.Reuse -> own!!
                is DevDisplayRules.Decision.Make -> {
                    for (id in decision.closeIdle) all.firstOrNull { it.id == id }?.let { closeShown(context, it) }
                    make(context, fingerprint, agent, Kind.HIDDEN)
                }
            }.also { it.lastUsed = SystemClock.uptimeMillis() }
        }
        // Background runs may have gone off while this waited its turn: its display goes rather than outlive the switch.
        backgroundRefusal(context)?.let {
            closeShown(context, s)
            throw LinkError.denied(it)
        }
        moved.remove(key(fingerprint, agent))
        return JSONObject().put("id", s.id).put("w", s.w).put("h", s.h).put("dpi", s.dpi).put("pkg", s.pkg ?: JSONObject.NULL)
    }

    /**
     * Opens [pkg] on background run [s]'s display through the lane, as the launcher does, so a task of the app the
     * person left in recents moves there as it was.
     */
    private suspend fun openHidden(context: Context, s: Shown, pkg: String, fresh: Boolean) {
        val component = launcherOf(context, pkg)
        launchHidden(context, s, pkg) { BackgroundRules.launch(s.id, component.flattenToString(), fresh) }
    }

    /**
     * `intent` on a background run's display: [intent] (already resolved to [pkg] and checked) started there through
     * the lane, since Android lets only the shell start activities on a display CalmOS made.
     */
    suspend fun startIntentHere(context: Context, intent: android.content.Intent, pkg: String) {
        val s = byId(current())?.takeIf { it.kind == Kind.HIDDEN } ?: throw LinkError.failed(BackgroundRules.GONE)
        @Suppress("DEPRECATION")
        val extras = intent.extras?.let { b -> b.keySet().associateWith { b.get(it) } }.orEmpty()
        val parts = BackgroundRules.IntentParts(
            action = intent.action,
            data = intent.dataString,
            type = intent.type,
            categories = intent.categories?.toList().orEmpty(),
            pkg = intent.`package`,
            component = intent.component?.flattenToString(),
            extras = extras,
        )
        val argv = BackgroundRules.intent(s.id, parts) ?: throw LinkError.failed("That intent can't be passed to a hidden display. Tap through the app instead.")
        launchHidden(context, s, pkg) { argv }
    }

    /**
     * Starts [pkg] on background run [s]'s display with the `am start` [argv] gives, holding [pkg] (and the app it held)
     * for this run until the launch ends. Refused while [pkg] is in front on the person's screen or another run holds
     * it. An app Android puts on the person's screen instead is reported, never acted on hidden.
     */
    private suspend fun launchHidden(context: Context, s: Shown, pkg: String, argv: () -> List<String>) {
        backgroundRefusal(context)?.let { throw LinkError.denied(it) }
        AgentScreen.ensureAllowedApp(context, pkg)
        val service = PhoneControlService.running ?: throw LinkError.denied(LinkAgent.CONTROL_OFF)
        val label = DevMode.labelOf(context, pkg)
        BackgroundRules.inFront(pkg, label, phoneFront(service))?.let { throw LinkError.busy(it) }
        val before = opening.withLock {
            val now = SystemClock.uptimeMillis()
            val others = shown.filter { it !== s }
            DevDisplayRules.taken(
                pkg,
                others.map { slot(context, it, s.owner) },
                idle = { slot -> others.firstOrNull { it.id == slot.id }?.let { idle(it, now) } ?: true },
                nowMs = System.currentTimeMillis(),
            )?.let { throw LinkError.busy(it) }
            s.pkg.also {
                s.leaving = it?.takeIf { p -> p != pkg }
                s.pkg = pkg
            }
        }
        var opened = false
        try {
            stopping.await(pkg)
            val out = DevShell.own(context, argv(), LAUNCH_MS)
            BackgroundRules.startFailure(out.optString("out"))?.let { throw LinkError.failed("Android wouldn't open $label on the hidden display: $it") }
            waitForApp(service, s.id, pkg)
            // It wasn't in front on the person's screen before the launch, so in front there now means Android put it there.
            if (phoneFront(service) == pkg) {
                throw LinkError.failed(
                    "Android opened $label on the person's screen instead of the hidden display: it won't run on another display. It's left there for them; work on the phone's screen (open_app with background false) or leave it.",
                )
            }
            opened = true
            s.lastUsed = SystemClock.uptimeMillis()
        } finally {
            withContext(NonCancellable) {
                opening.withLock {
                    if (!opened && s.pkg == pkg) s.pkg = before
                    s.leaving = null
                }
            }
        }
    }

    /**
     * Moves background run [s]'s app [pkg] onto the person's screen, as it is, and ends the run there: the display
     * closes only once the app shows on the phone's screen, so a phone that won't move it keeps the run as it was.
     */
    private suspend fun showOn(context: Context, service: PhoneControlService, s: Shown, pkg: String): JSONObject {
        val label = DevMode.labelOf(context, pkg)
        val component = launcherOf(context, pkg)
        val out = DevShell.own(context, BackgroundRules.launch(Display.DEFAULT_DISPLAY, component.flattenToString(), fresh = false), LAUNCH_MS)
        BackgroundRules.startFailure(out.optString("out"))?.let { throw LinkError.failed("Android wouldn't move $label onto the person's screen: $it") }
        if (!waitForApp(service, Display.DEFAULT_DISPLAY, pkg)) {
            throw LinkError.failed("Android didn't move $label onto the person's screen, so the background run goes on as it was.")
        }
        moved[key(s.owner, s.agent)] = s.id
        closeShown(context, s)
        return JSONObject().put("moved", true).put("pkg", pkg).put("label", label)
    }

    /**
     * The hand-off notification's tap for background run display [id] ([AgentNotices.handOff]): its app comes onto
     * the person's screen, where the step waits. False when it couldn't.
     */
    suspend fun showFromNotification(context: Context, id: Int): Boolean {
        val s = byId(id)?.takeIf { it.kind == Kind.HIDDEN } ?: return false
        val pkg = s.pkg ?: return false
        val service = PhoneControlService.running ?: return false
        return runCatching { showOn(context.applicationContext, service, s, pkg) }.isSuccess
    }

    /** Whether [pkg] comes to show on [display] within a few seconds; true when the phone doesn't list that display's windows. */
    private suspend fun waitForApp(service: AccessibilityService, display: Int, pkg: String): Boolean {
        val until = SystemClock.uptimeMillis() + SEEN_MS
        var listed = false
        while (true) {
            when (hasApp(service, display, pkg)) {
                true -> return true
                false -> listed = true
                null -> Unit
            }
            // A hidden display whose windows were never listed can't be told about: taken as shown.
            if (SystemClock.uptimeMillis() >= until) return display != Display.DEFAULT_DISPLAY && !listed
            delay(250)
        }
    }

    /** The app in front on the phone's own screen, whatever display this request acts on. */
    private fun phoneFront(service: AccessibilityService): String? {
        if (!supported()) return null
        val windows = windowsOn(service, Display.DEFAULT_DISPLAY)
        try {
            val front = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer } ?: return null
            val root = runCatching { front.root }.getOrNull() ?: return null
            return root.packageName?.toString().also { root.release() }
        } finally {
            windows.forEach { it.release() }
        }
    }

    // ---- closing ------------------------------------------------------------------

    /** Closes test displays: [agent]'s of [fingerprint], every one of [fingerprint]'s, or every one with null. Their apps go with them. */
    fun close(context: Context, fingerprint: String?, agent: String? = null) {
        val gone = synchronized(lock) {
            val (out, kept) = shown.partition { (fingerprint == null || it.owner == fingerprint) && (agent == null || it.agent == agent) }
            shown = kept
            moved.keys.removeAll { k -> (fingerprint == null || k.startsWith(fingerprint + "\u0000")) && (agent == null || k.endsWith("\u0000" + agent)) }
            out.map { it to stopper(context, it) }
        }
        for ((s, stop) in gone) finish(s, stop)
    }

    /** Closes the one display [s], if it is still open. */
    private fun closeShown(context: Context, s: Shown) {
        val stop = synchronized(lock) {
            if (shown.none { it === s }) return
            shown = shown.filter { it !== s }
            stopper(context, s)
        }
        finish(s, stop)
    }

    /**
     * Closes every idle display but [keep] that still holds [pkg], waiting for its app to stop, so that stop
     * can't land on a run of [pkg] starting now.
     */
    private suspend fun closeIdleHolding(context: Context, pkg: String, keep: Shown?) {
        val now = SystemClock.uptimeMillis()
        val gone = synchronized(lock) {
            val (out, kept) = shown.partition { it !== keep && it.pkg == pkg && idle(it, now) }
            shown = kept
            out
        }
        val app = context.applicationContext
        for (s in gone) {
            if (!s.destroys && DevShell.usable(app)) {
                withContext(Dispatchers.IO) { runCatching { DevShell.own(app, listOf("am", "force-stop", pkg), KEY_MS) } }
            }
            release(s)
        }
    }

    /**
     * The stop of [s]'s app, made under [lock] as the display leaves the list, so a run of that app opening once
     * the display is gone always finds the stop and waits for it. Null when nothing needs stopping.
     */
    private fun stopper(context: Context, s: Shown): Job? {
        val app = context.applicationContext
        val pkg = s.pkg
        // Without the flag that takes its apps along, they'd land on the phone's screen: stopped first.
        if (s.destroys || pkg == null || !DevShell.usable(app)) return null
        return Link.scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                runCatching { DevShell.own(app, listOf("am", "force-stop", pkg), KEY_MS) }
            } finally {
                release(s)
            }
        }.also { stopping.track(pkg, it) }
    }

    private fun finish(s: Shown, stop: Job?) {
        if (stop == null) release(s) else stop.start()
    }

    private fun release(s: Shown) {
        stepped.remove(s.id)
        runCatching { s.display.release() }
        synchronized(s) {
            s.held?.close()
            s.held = null
        }
        runCatching { s.reader.close() }
        s.thread.quitSafely()
        // The last test display gone: the phone's keyboard is the person's again. Checked under the lock, so a display
        // that opened meanwhile, whose run already hid the keyboard, keeps it hidden.
        synchronized(keyboardLock) { if (shown.isEmpty()) setKeyboardHidden(null, false) }
        refreshEvents()
    }

    /**
     * Dev Mode or the option went off: test displays go, and with Dev Mode (and so the debugging lane) off,
     * background runs' too.
     */
    fun settingChanged(context: Context) {
        if (!DevShell.enabled(context)) closeWhere(context) { it.kind == Kind.HIDDEN }
        if (!enabled(context)) closeWhere(context) { it.kind == Kind.TEST }
    }

    /** Settings > Labs > Background runs went off: every background run ends, its app's screen with it. */
    fun backgroundChanged(context: Context) {
        if (!backgroundOn(context)) closeWhere(context) { it.kind == Kind.HIDDEN }
    }

    private fun closeWhere(context: Context, which: (Shown) -> Boolean) {
        val gone = synchronized(lock) {
            val (out, kept) = shown.partition(which)
            shown = kept
            out.map { it to stopper(context, it) }
        }
        for ((s, stop) in gone) finish(s, stop)
    }

    private const val IDLE_CHECK_MS = 60_000L

    private val idleCheck = object : Runnable {
        override fun run() {
            // No call from a run's agent for a while: that run was dropped.
            for (s in shown) if (idle(s)) closeShown(s.app, s)
            if (shown.isNotEmpty()) main.postDelayed(this, IDLE_CHECK_MS)
        }
    }
}

package com.vkpdeveloper.ftw.link

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import com.vkpdeveloper.ftw.assistant.ScreenContext
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min

/**
 * What agent control reads from the phone's screen, through [PhoneControlService]
 * (full build only, where its configuration may read windows and take
 * screenshots): the views in the windows that matter, as [AgentNode]s, kept
 * with the live views behind them so an agent's element numbers can be acted
 * on; screenshots; and waiting for the screen to settle after an action.
 *
 * Off-limits, here for every read: a screen that is off or locked, payment and
 * banking apps ([ScreenContext.isMoneyApp]) and apps behind App lock.
 */
internal object AgentScreen {
    const val MONEY = "Payment and banking apps are off-limits to agents"
    const val APP_LOCKED = "This app is locked on the phone"
    const val LOCKED = "Unlock the phone first"
    const val SCREEN_OFF = "Turn on the phone's screen first"
    private const val NOT_READY = "The phone's screen isn't ready to read. Try again in a moment."
    private const val NO_SHOT = "The phone didn't take the screenshot"

    /** Views walked at most in one read; a screen has far fewer. */
    private const val MAX_WALK = 6_000
    private const val MAX_DEPTH = 80

    /** How often a settle looks again for a spinner that is still up. */
    private const val SPINNER_LOOK_MS = 100L
    /** Views looked at, at most, for a spinner. */
    private const val MAX_LOOK = 1_500

    /**
     * One read of the screen. [handles] are the live views behind the kept
     * ones, by number; they are never recycled, so an action on one is safe
     * while a newer read replaces this one.
     */
    class Reading(
        val snap: Int,
        val pkg: String,
        val app: String,
        val title: String?,
        val w: Int,
        val h: Int,
        val rotation: Int,
        val keyboard: Boolean,
        val nodes: List<AgentNode>,
        val kept: List<AgentTree.Kept>,
        private val handles: Array<AccessibilityNodeInfo?>,
        /** The test display it was read on ([DevDisplay]); null for the phone's own screen. */
        val display: Int? = null,
        /** Each window's app, by its root's place in [nodes] (Dev Mode's inspector keeps to the test app's own windows). */
        val windowPkgs: Map<Int, String> = emptyMap(),
    ) {
        fun handle(i: Int): AccessibilityNodeInfo? = handles.getOrNull(i)

        fun node(i: Int): AgentNode = nodes[kept[i].raw]

        fun json(): JSONObject = AgentTree.screenJson(pkg, app, title, w, h, rotation, keyboard, nodes, kept, snap)
    }

    // ---- what is off-limits ---------------------------------------------------

    /** Refuses with the screen off or the phone locked. */
    fun ensureAwake(context: Context) {
        val power = context.getSystemService(PowerManager::class.java)
        if (power != null && !power.isInteractive) throw LinkError.failed(SCREEN_OFF)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (keyguard == null || keyguard.isKeyguardLocked) throw LinkError.failed(LOCKED)
    }

    /** Refuses payment and banking apps and apps behind App lock. */
    fun ensureAllowedApp(context: Context, pkg: String) {
        if (ScreenContext.isMoneyApp(pkg)) throw LinkError.denied(MONEY)
        if (appLocked(context, pkg)) throw LinkError.denied(APP_LOCKED)
    }

    private fun blocked(context: Context, pkg: String): Boolean = ScreenContext.isMoneyApp(pkg) || appLocked(context, pkg)

    private fun appLocked(context: Context, pkg: String): Boolean {
        val prefs = Prefs(context)
        return prefs.appLockEnabled && pkg in prefs.appLockPackages
    }

    /** The package of the app in front, or null while Android has no active window. */
    fun foreground(service: AccessibilityService): String? {
        val root = DevDisplay.activeRoot(service) ?: return null
        val pkg = root.packageName?.toString()
        root.release()
        return pkg
    }

    /** Whether the service was bound with the full build's configuration, which reads windows. */
    fun canRead(service: AccessibilityService): Boolean =
        ((service.serviceInfo?.capabilities ?: 0) and AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT) != 0

    fun canScreenshot(service: AccessibilityService): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            ((service.serviceInfo?.capabilities ?: 0) and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT) != 0

    // ---- reading ----------------------------------------------------------

    /**
     * Reads the screen as an agent sees it ([AgentTree.flatten]); [snap] is the
     * read's number, -1 for one only used inside the phone. A moment between
     * windows (Android has no active window yet) is tried again a few times.
     */
    suspend fun read(context: Context, service: PhoneControlService, all: Boolean, snap: Int): Reading {
        ensureAwake(context)
        repeat(4) { attempt ->
            readOnce(context, service, all, snap)?.let { return it }
            if (attempt < 3) delay(120)
        }
        throw LinkError.failed(if (DevDisplay.onTestDisplay) DevDisplay.NO_TREE else NOT_READY)
    }

    /**
     * [read] for a touch at a point: on the test display, whose windows some phones
     * don't list, null when there is no element list, so the touch still goes.
     */
    suspend fun readForPoint(context: Context, service: PhoneControlService): Reading? {
        if (!DevDisplay.onTestDisplay) return read(context, service, false, -1)
        ensureAwake(context)
        repeat(4) { attempt ->
            readOnce(context, service, false, -1)?.let { return it }
            if (attempt < 3) delay(120)
        }
        return null
    }

    private fun readOnce(context: Context, service: PhoneControlService, all: Boolean, snap: Int): Reading? {
        val (w, h) = DevDisplay.size(service)
        val picked = pickRoots(context, service, w, h) ?: return null
        val roots = ArrayList(picked.roots)
        try {
            val pkg = picked.pkg
            val nodes = ArrayList<AgentNode>()
            val live = ArrayList<AccessibilityNodeInfo>()
            val windowPkgs = HashMap<Int, String>()
            for ((root, z) in roots) {
                val start = nodes.size
                val rootPkg = root.packageName?.toString().orEmpty()
                walk(root, z, nodes, live)
                if (nodes.size > start) windowPkgs[start] = rootPkg
            }
            roots.clear()
            val kept = AgentTree.flatten(nodes, w, h, all)
            val handles = arrayOfNulls<AccessibilityNodeInfo>(kept.size)
            val keep = BooleanArray(live.size)
            kept.forEach {
                handles[it.i] = live[it.raw]
                keep[it.raw] = true
            }
            // Views not kept go back to Android's pool (before Android 13; a no-op after).
            live.forEachIndexed { index, info -> if (!keep[index]) info.release() }
            return Reading(
                snap = snap,
                pkg = pkg,
                app = appLabel(context, pkg),
                title = picked.title,
                w = w,
                h = h,
                rotation = rotation(context),
                keyboard = picked.keyboard,
                nodes = nodes,
                kept = kept,
                handles = handles,
                display = DevDisplay.current(),
                windowPkgs = windowPkgs,
            )
        } finally {
            roots.forEach { it.first.release() }
        }
    }

    /** The windows a read covers: the app in front's [pkg] and window [title], and each root with its z, the one in front first. */
    internal class PickedRoots(val pkg: String, val title: String?, val roots: List<Pair<AccessibilityNodeInfo, Int>>, val keyboard: Boolean)

    /**
     * The roots of the windows an agent's read covers ([AgentTree.pickWindows]):
     * the one in front, then any other app beside or over it (split screen),
     * left out when it is off-limits itself. Null while Android has no active
     * window; throws when the app in front is off-limits. The caller releases
     * the roots.
     */
    internal fun pickRoots(context: Context, service: AccessibilityService, w: Int, h: Int): PickedRoots? {
        val windows = DevDisplay.windows(service)
        val roots = ArrayList<Pair<AccessibilityNodeInfo, Int>>()
        var handedOver = false
        try {
            val facts = DevDisplay.markFront(windows.map(::facts))
            val picked = AgentTree.pickWindows(facts, w, h)
            val activePick = picked.firstOrNull { facts[it.index].active }
            val activeRoot = activePick?.let { runCatching { windows[it.index].root }.getOrNull() }
                ?: DevDisplay.activeRoot(service)
                ?: return null
            val pkg = activeRoot.packageName?.toString().orEmpty()
            if (pkg.isNotEmpty() && (blocked(context, pkg) || DevDisplay.onTestDisplay && !DevDisplay.allowedThere(context, pkg))) {
                activeRoot.release()
                ensureAllowedApp(context, pkg)
                DevDisplay.ensureAllowedThere(context, pkg)
            }
            val title = activePick?.let { AgentRules.clean(windows[it.index].title, 120) }
            roots += activeRoot to (activePick?.z ?: 0)
            for (pick in picked) {
                if (pick === activePick) continue
                val root = runCatching { windows[pick.index].root }.getOrNull() ?: continue
                val rootPkg = root.packageName?.toString().orEmpty()
                // Another app beside or over the one in front: left out when it is off-limits itself.
                if (rootPkg.isNotEmpty() && rootPkg != pkg && (blocked(context, rootPkg) || DevDisplay.onTestDisplay && !DevDisplay.allowedThere(context, rootPkg))) {
                    root.release()
                    continue
                }
                roots += root to pick.z
            }
            handedOver = true
            return PickedRoots(pkg, title, roots, facts.any { it.kind == AgentWindow.Kind.KEYBOARD })
        } finally {
            if (!handedOver) roots.forEach { it.first.release() }
            windows.forEach { it.release() }
        }
    }

    private fun facts(window: AccessibilityWindowInfo): AgentWindow {
        val bounds = Rect()
        window.getBoundsInScreen(bounds)
        val kind = when (window.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> AgentWindow.Kind.APP
            AccessibilityWindowInfo.TYPE_SYSTEM -> AgentWindow.Kind.SYSTEM
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> AgentWindow.Kind.KEYBOARD
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> AgentWindow.Kind.OVERLAY
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> AgentWindow.Kind.DIVIDER
            else -> AgentWindow.Kind.OTHER
        }
        return AgentWindow(kind, window.isActive, window.layer, bounds.left, bounds.top, bounds.right, bounds.bottom)
    }

    /** Depth first, a parent before its children, as [AgentNode] lists are kept. */
    private fun walk(root: AccessibilityNodeInfo, z: Int, nodes: MutableList<AgentNode>, live: MutableList<AccessibilityNodeInfo>) {
        val stack = ArrayDeque<Triple<AccessibilityNodeInfo, Int, Int>>()
        stack.addLast(Triple(root, -1, 0))
        while (stack.isNotEmpty()) {
            val (info, parent, depth) = stack.removeAt(stack.lastIndex)
            if (nodes.size >= MAX_WALK) {
                info.release()
                continue
            }
            val index = nodes.size
            nodes += describe(info, parent, depth, z)
            live += info
            if (depth >= MAX_DEPTH) continue
            for (c in info.childCount - 1 downTo 0) {
                val child = runCatching { info.getChild(c) }.getOrNull() ?: continue
                stack.addLast(Triple(child, index, depth + 1))
            }
        }
    }

    /** One view as an [AgentNode]. A password field's text is never read. */
    fun describe(info: AccessibilityNodeInfo, parent: Int = -1, depth: Int = 0, z: Int = 0): AgentNode {
        val bounds = Rect()
        info.getBoundsInScreen(bounds)
        val pw = isPassword(info)
        val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && info.isShowingHintText
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) AgentRules.clean(info.hintText) else null
        val cls = AgentTree.shortClass(info.className)
        // A password field says no range either: its value is the person's.
        val range = if (pw) null else info.rangeInfo
        return AgentNode(
            parent = parent,
            depth = depth,
            cls = cls,
            text = if (pw || showingHint) null else AgentRules.clean(info.text),
            desc = if (pw) null else AgentRules.clean(info.contentDescription),
            hint = hint,
            id = AgentTree.shortId(info.viewIdResourceName),
            l = bounds.left,
            t = bounds.top,
            r = bounds.right,
            b = bounds.bottom,
            visible = info.isVisibleToUser,
            click = info.isClickable,
            long = info.isLongClickable,
            edit = info.isEditable,
            scroll = info.isScrollable,
            check = info.isCheckable,
            checked = info.isChecked,
            sel = info.isSelected,
            focus = info.isFocused,
            enabled = info.isEnabled,
            pw = pw,
            z = z,
            rng = range?.let { AgentRange(it.min, it.max, it.current) },
            pick = AgentTree.isPicker(cls, info.isScrollable, range != null),
            focusable = info.isFocusable,
        )
    }

    fun isPassword(info: AccessibilityNodeInfo): Boolean = info.isPassword || ScreenContext.isPasswordInput(info.inputType)

    /** A field's text as typed, without the hint Android reports in its place while it is empty. */
    fun currentText(info: AccessibilityNodeInfo): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && info.isShowingHintText) return ""
        return info.text?.toString().orEmpty()
    }

    /** Whether [info] sits in a SearchView, a few parents up at most. */
    fun inSearchView(info: AccessibilityNodeInfo): Boolean {
        var at = runCatching { info.parent }.getOrNull()
        var steps = 0
        while (at != null && steps++ < 12) {
            val cls = at.className?.toString().orEmpty()
            if ("SearchView" in cls || "SearchBar" in cls) {
                at.release()
                return true
            }
            val next = runCatching { at.parent }.getOrNull()
            at.release()
            at = next
        }
        at?.release()
        return false
    }

    private val labels = ConcurrentHashMap<String, String>()

    fun appLabel(context: Context, pkg: String): String {
        if (pkg.isEmpty()) return "an app"
        labels[pkg]?.let { return it }
        val label = runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull()?.let { AgentRules.clean(it, 60) } ?: pkg
        labels[pkg] = label
        return label
    }

    private fun rotation(context: Context): Int {
        // The test display doesn't turn.
        if (DevDisplay.onTestDisplay) return 0
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return 0
        return display.rotation * 90
    }

    // ---- settling ----------------------------------------------------------

    /**
     * Waits after an action at [since] (uptime) until the screen settles, by
     * [AgentSettle]'s rules over the service's events, at most [capMs] in all:
     * [front] is the app that was in front, [anyApp] counts every app
     * (for the system's own screens). While a loading spinner shows, it keeps
     * waiting, unless not [spinners] (typing, where suggestions spin); with
     * [wantPkg], also until that app is in front.
     */
    suspend fun settle(
        context: Context,
        service: PhoneControlService,
        since: Long,
        capMs: Long,
        front: String?,
        wantPkg: String? = null,
        anyApp: Boolean = false,
        spinners: Boolean = true,
    ) {
        val deadline = since + capMs
        val ignored = setOfNotNull(AgentSettle.SYSTEM_UI, keyboardPackage(context))
        val rules = AgentSettle(since, wantPkg ?: front, ignored, anyApp)
        // While test displays are open, only this display's events: one agent's app doesn't hold up another's settle.
        val display = if (DevDisplay.anyOpen) DevDisplay.current() else null
        var seq = 0L
        while (true) {
            seq = service.events.drain(seq, display, rules::feed)
            val now = SystemClock.uptimeMillis()
            if (now >= deadline) return
            val quietAt = rules.quietAt()
            if (now < quietAt) {
                delay(max(min(quietAt, deadline) - now, 5L))
                continue
            }
            val waitApp = wantPkg != null && foreground(service) != wantPkg
            if (!waitApp && (!spinners || !loading(service))) return
            delay(min(SPINNER_LOOK_MS, deadline - now))
        }
    }

    /** The keyboard's app, whose windows never count as the app in front. */
    private fun keyboardPackage(context: Context): String? = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
    }.getOrNull()?.substringBefore('/')?.takeIf { it.isNotBlank() }

    /** Whether the app in front shows a loading spinner ([AgentSettle.isSpinner]) where the person can see it. */
    private fun loading(service: AccessibilityService): Boolean {
        val root = DevDisplay.activeRoot(service) ?: return false
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var looked = 0
        try {
            while (stack.isNotEmpty() && looked++ < MAX_LOOK) {
                val info = stack.removeAt(stack.lastIndex)
                try {
                    if (!info.isVisibleToUser) continue
                    if (AgentSettle.isSpinner(info.className, info.rangeInfo != null)) return true
                    for (c in info.childCount - 1 downTo 0) {
                        runCatching { info.getChild(c) }.getOrNull()?.let { stack.addLast(it) }
                    }
                } finally {
                    info.release()
                }
            }
            return false
        } finally {
            stack.forEach { it.release() }
        }
    }

    // ---- screenshots -------------------------------------------------------

    private val shotThread: Executor by lazy { Executors.newSingleThreadExecutor() }

    private class ShotFailed(val code: Int) : Exception("Screenshot failed ($code)")

    /** A JPEG of the screen as it is, its long side at most [maxSize]. Android 11+. */
    suspend fun screenshot(context: Context, service: PhoneControlService, maxSize: Int, quality: Int): JSONObject =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            screenshotR(context, service, maxSize, quality)
        } else {
            throw LinkError.unsupported("Screenshots need Android 11 or newer")
        }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun screenshotR(context: Context, service: PhoneControlService, maxSize: Int, quality: Int): JSONObject {
        ensureAwake(context)
        ensureVisibleAppsAllowed(context, service)
        if (!DevDisplay.onTestDisplay && !canScreenshot(service)) {
            throw LinkError.unsupported("Turn Control from computers off and on again in Android's Accessibility settings to allow screenshots")
        }
        val (screenW, screenH) = DevDisplay.size(service)
        val bitmap = if (DevDisplay.onTestDisplay) {
            // Dev Mode's test display: the frame CalmOS keeps of it, which Android's screenshot (the phone's screen) doesn't show.
            DevDisplay.frame() ?: throw LinkError.failed("The test display hasn't drawn yet. Try again in a moment.")
        } else {
            AgentPointer.outOfShot { capture(service) }
        }
        return withContext(Dispatchers.Default) {
            // On a hidden display, an app that blocks screenshots draws black; the computer says to read the screen instead.
            val blank = DevDisplay.onTestDisplay && DevDisplay.looksBlank(bitmap)
            encode(bitmap, maxSize.coerceIn(240, 4096), quality.coerceIn(20, 95))
                .put("sw", screenW)
                .put("sh", screenH)
                .apply { if (blank) put("blank", true) }
        }
    }

    /** The app in front, and any app beside or over it, must not be off-limits: a screenshot shows them all. */
    private fun ensureVisibleAppsAllowed(context: Context, service: AccessibilityService) {
        foreground(service)?.let {
            ensureAllowedApp(context, it)
            DevDisplay.ensureAllowedThere(context, it)
        }
        val windows = DevDisplay.windows(service)
        try {
            windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.forEach { window ->
                val root = runCatching { window.root }.getOrNull() ?: return@forEach
                val pkg = root.packageName?.toString()
                root.release()
                if (pkg != null) {
                    ensureAllowedApp(context, pkg)
                    DevDisplay.ensureAllowedThere(context, pkg)
                }
            }
        } finally {
            windows.forEach { it.release() }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun capture(service: AccessibilityService): Bitmap {
        try {
            return captureOnce(service)
        } catch (e: ShotFailed) {
            // Android allows one screenshot a second (Android 11), or one every 333 ms (12 and later): wait out the rest once.
            if (e.code != AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) throw LinkError.failed(NO_SHOT)
        }
        delay(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 350 else 1_050)
        try {
            return captureOnce(service)
        } catch (e: ShotFailed) {
            throw LinkError.failed(NO_SHOT)
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun captureOnce(service: AccessibilityService): Bitmap = suspendCancellableCoroutine { done ->
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            shotThread,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    val buffer = screenshot.hardwareBuffer
                    // A hardware bitmap can't be scaled or compressed in software: one copy into memory, here, off the main thread.
                    val bitmap = try {
                        Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)?.let { hardware ->
                            hardware.copy(Bitmap.Config.ARGB_8888, false).also { hardware.recycle() }
                        }
                    } catch (e: RuntimeException) {
                        null
                    } finally {
                        buffer.close()
                    }
                    if (!done.isActive) {
                        bitmap?.recycle()
                    } else if (bitmap == null) {
                        done.resumeWithException(ShotFailed(-1))
                    } else {
                        done.resume(bitmap)
                    }
                }

                override fun onFailure(errorCode: Int) {
                    if (done.isActive) done.resumeWithException(ShotFailed(errorCode))
                }
            },
        )
    }

    private fun encode(bitmap: Bitmap, maxSize: Int, quality: Int): JSONObject {
        val (w, h) = AgentTree.fit(bitmap.width, bitmap.height, maxSize)
        val scaled = if (w != bitmap.width || h != bitmap.height) {
            Bitmap.createScaledBitmap(bitmap, w, h, true).also { if (it !== bitmap) bitmap.recycle() }
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream(max(16 * 1024, w * h / 6))
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        scaled.recycle()
        return JSONObject()
            .put("mime", "image/jpeg")
            .put("data", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
            .put("w", w)
            .put("h", h)
    }
}

/** Gives a view back to Android's pool before Android 13, where that still mattered; never for one still in use. */
@Suppress("DEPRECATION")
internal fun AccessibilityNodeInfo.release() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) runCatching { recycle() }
}

@Suppress("DEPRECATION")
internal fun AccessibilityWindowInfo.release() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) runCatching { recycle() }
}

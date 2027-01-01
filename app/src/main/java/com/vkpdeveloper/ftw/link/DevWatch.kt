package com.vkpdeveloper.ftw.link

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Dev Mode's crash watch while a test run is on (`dev.watch`): Android's
 * "keeps stopping" and "isn't responding" dialogs for the app under test,
 * the app closing back to the home screen, which is how a first crash
 * looks when Android shows no dialog, and, while it runs on a test display,
 * a screen it opens on the phone's own display instead ("phone"): Android
 * puts a window an app starts in a new task, other apps it opens (a sign-in,
 * the browser, a share sheet) and the system's crash dialogs there, where the
 * person sees them, and doesn't let CalmOS keep them on the test display.
 * Read from the accessibility events CalmOS's one service already gets;
 * nothing is pressed. With the debugging
 * lane the computer also reads logcat's crash buffer for the stack traces.
 */
object DevWatch {
    private const val SYSTEM = "android"
    private const val MAX_EVENTS = 200
    private const val SAME_MS = 3_000L
    /** A test display without the app is looked at again after this long, so an app between two screens doesn't count as gone. */
    private const val GONE_MS = 1_500L
    /** Crash and freeze dialogs' buttons in the system's own layout. */
    private val CRASH_IDS = listOf("android:id/aerr_close", "android:id/aerr_restart", "android:id/aerr_app_info", "android:id/aerr_report")
    private const val ANR_ID = "android:id/aerr_wait"
    private const val TITLE_ID = "android:id/alertTitle"
    private const val SYSTEM_UI = "com.android.systemui"
    /** A new screen on the phone's own display this soon after a step on a test display is put down to that run. */
    private const val STEP_MS = 5_000L

    /** The events the service listens to while a run is on. */
    const val EVENTS = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED

    private class Watch(val computer: String, val pkg: String, val label: String, val home: Set<String>) {
        val events = mutableListOf<JSONObject>()
        @Volatile var front = false
        /** Seen on Dev Mode's test display, where leaving means its window went, not the home screen coming up. */
        @Volatile var onDisplay = false
        /** A second look at a test display without the app is due. */
        @Volatile var recheck = false
        var lastText = ""
        var lastAt = 0L

        fun add(kind: String, text: String) {
            synchronized(events) {
                val now = System.currentTimeMillis()
                if (text == lastText && now - lastAt < SAME_MS) return
                lastText = text
                lastAt = now
                if (events.size < MAX_EVENTS) events += JSONObject().put("at", now).put("kind", kind).put("pkg", pkg).put("text", text)
            }
        }
    }

    private val watching = ConcurrentHashMap<String, Watch>()
    /** The app last in front on the phone's own screen, so only one that newly opens there is put down to a run. */
    @Volatile private var phoneFront: String? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }

    val active: Boolean get() = watching.isNotEmpty()

    /**
     * Watches are kept per test run ([run], the computer's run id), so two
     * runs on the same app each get the whole set of events and one run's
     * finish doesn't end the other's watch.
     */
    private fun key(computer: String, pkg: String, run: String) = "$computer\u0000$run\u0000$pkg"

    /** Starts watching [pkg] for the run [run] of the computer [computer] (its link fingerprint). */
    fun start(context: Context, computer: String, pkg: String, run: String = "") {
        watching[key(computer, pkg, run)] = Watch(computer, pkg, DevMode.labelOf(context, pkg), homeApps(context))
        refresh()
    }

    fun stop(computer: String, pkg: String, run: String = ""): JSONArray {
        val watch = watching.remove(key(computer, pkg, run))
        refresh()
        return JSONArray(watch?.let { synchronized(it.events) { it.events.toList() } }.orEmpty())
    }

    fun stopAll() {
        watching.clear()
        refresh()
    }

    private fun refresh() = main.post { PhoneControlService.running?.refreshEvents() }

    fun onEvent(service: AccessibilityService, event: AccessibilityEvent) {
        if (watching.isEmpty()) return
        val type = event.eventType
        // Windows coming and going name no app, so they have no package here.
        val pkg = event.packageName?.toString()
        if (pkg == SYSTEM) {
            dialog(service)
            return
        }
        for (watch in watching.values) {
            if (looksOn(type, own = pkg == watch.pkg, seen = watch.onDisplay)) look(service, watch, type)
        }
        if (pkg == null || type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && event.displayId == Display.DEFAULT_DISPLAY && DevDisplay.anyOpen) {
            onPhone(service, pkg)
        }
        for (watch in watching.values) {
            if (DevDisplay.openFor(watch.computer, watch.pkg) != null) continue
            when {
                pkg == watch.pkg -> watch.front = true
                watch.front && pkg in watch.home -> {
                    watch.front = false
                    watch.add("left", "${watch.label} closed back to the home screen (a crash with no dialog, or Home was pressed)")
                }
                watch.front && pkg != "com.android.systemui" && !pkg.contains("inputmethod") -> watch.front = false
            }
        }
    }

    /**
     * Whether an event of [type] can change what a test display shows: windows
     * came, went or changed. Until the app under watch was [seen] there, any
     * event of its [own] counts too: a first window can come up before the
     * phone can read whose it is, and a run on an app never seen there could
     * not tell that it left.
     */
    internal fun looksOn(type: Int, own: Boolean, seen: Boolean): Boolean = when (type) {
        AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> true
        else -> own && !seen
    }

    /** Whether [watch]'s app is on its test display, when it has one. */
    private fun look(service: AccessibilityService, watch: Watch, type: Int) {
        // On the test display the phone's own home screen is the person's: the app left when its window there went.
        val display = DevDisplay.openFor(watch.computer, watch.pkg) ?: return
        val there = DevDisplay.hasApp(service, display, watch.pkg)
        when {
            there == true -> watch.onDisplay = true
            !watch.onDisplay -> Unit
            // Windows that just changed may be halfway between two of its screens, so those get the second look.
            there == false && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED -> left(watch)
            // No windows at all: its last one went, or the phone lists none. Once it was seen there, the first.
            !watch.recheck -> {
                watch.recheck = true
                main.postDelayed({ lookAgain(watch) }, GONE_MS)
            }
        }
    }

    /** [pkg] came to the front of the phone's own screen while a test display is open: a run's screen that landed there? */
    private fun onPhone(service: AccessibilityService, pkg: String) {
        val previous = phoneFront
        phoneFront = pkg
        val ignored = setOfNotNull(SYSTEM_UI, service.packageName, AgentScreen.keyboardPackage(service))
        for (watch in watching.values) {
            val display = DevDisplay.openFor(watch.computer, watch.pkg) ?: continue
            when (DevDisplayRules.phoneScreen(pkg, previous, watch.pkg, DevDisplay.steppedLately(display, STEP_MS), ignored + watch.home)) {
                DevDisplayRules.PhoneLeak.SELF -> watch.add(
                    "phone",
                    "${watch.label} opened a screen on the phone's own display, where the person sees it, not on the test display. " +
                        "Android puts a screen an app opens in a new task there; the test display can't show or tap it.",
                )
                DevDisplayRules.PhoneLeak.LIKELY -> watch.add(
                    "phone",
                    "${DevMode.labelOf(service, pkg)} ($pkg) opened on the phone's own display right after a step on the test display, " +
                        "so ${watch.label} likely started it (a sign-in, the browser or a share). Android doesn't let another app open on a test display, " +
                        "so the person sees it and the test display can't tap it.",
                )
                null -> Unit
            }
        }
    }

    private fun left(watch: Watch) {
        watch.onDisplay = false
        watch.add("left", "${watch.label} closed on the test display (a crash with no dialog, or it finished)")
    }

    /** The second look at a test display: still without the app, it left. */
    private fun lookAgain(watch: Watch) {
        watch.recheck = false
        if (watching.values.none { it === watch } || !watch.onDisplay) return
        val service = PhoneControlService.running ?: return
        val display = DevDisplay.openFor(watch.computer, watch.pkg) ?: return
        if (DevDisplay.hasApp(service, display, watch.pkg) != true) left(watch)
    }

    /** A crash or freeze dialog from the system, for an app under watch. */
    private fun dialog(service: AccessibilityService) {
        // Every display's windows: an app on Dev Mode's test display may get its dialog there.
        val roots = DevDisplay.allRoots(service) +
            listOfNotNull(runCatching { service.rootInActiveWindow }.getOrNull())
        for (root in roots) {
            if (root.packageName?.toString() != SYSTEM) continue
            val anr = root.findAccessibilityNodeInfosByViewId(ANR_ID).isNotEmpty()
            val crash = !anr && CRASH_IDS.any { root.findAccessibilityNodeInfosByViewId(it).isNotEmpty() }
            if (!anr && !crash) continue
            val title = root.findAccessibilityNodeInfosByViewId(TITLE_ID).firstOrNull()?.text?.toString() ?: textOf(root)
            val onPhone = displayOf(root) == Display.DEFAULT_DISPLAY
            for (watch in watching.values) {
                if (!title.contains(watch.label, ignoreCase = true) && !title.contains(watch.pkg)) continue
                watch.front = false
                // A test display has no system dialogs of its own: Android shows this one on the phone's screen.
                val where = if (onPhone && DevDisplay.openFor(watch.computer, watch.pkg) != null) " (shown on the phone's own display)" else ""
                watch.add(if (anr) "anr" else "crash", title.trim().take(300) + where)
            }
        }
    }

    /** The display [root]'s window is on; null before Android 11. */
    private fun displayOf(root: AccessibilityNodeInfo): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val window = runCatching { root.window }.getOrNull() ?: return null
        return window.displayId.also { window.release() }
    }

    private fun textOf(root: AccessibilityNodeInfo): String {
        val parts = mutableListOf<String>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            n.text?.let { parts += it.toString() }
            if (depth < 6 && parts.size < 20) for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        return parts.joinToString(" ")
    }

    private fun homeApps(context: Context): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        @Suppress("DEPRECATION")
        val found = runCatching { context.packageManager.queryIntentActivities(intent, 0).map { it.activityInfo.packageName } }.getOrDefault(emptyList())
        return (found + context.packageName).toSet()
    }
}

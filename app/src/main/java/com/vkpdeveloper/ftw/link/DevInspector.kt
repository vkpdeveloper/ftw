package com.vkpdeveloper.ftw.link

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Dev Mode's Inspect (Settings > Labs > Dev Mode, or Inspect on a test app's
 * sheet; full build): thin outlines over a test app's elements, a small
 * floating panel with Pick, Previous, Next, Issues and Close, each element's
 * class, id, words, size and flags, and the problems [DevA11yChecks] finds.
 * Agents get the same check with `dev.inspect` ([inspect]).
 *
 * It reads the screen as agents do ([AgentScreen.read], so payment, banking
 * and locked apps stay off-limits and password fields are never read), only
 * while a test app is in front and only the test app's own windows; over any
 * other app it draws nothing and the panel says so. It reads again on window
 * changes, at most twice a second, only while it is on, and turns itself off
 * after [IDLE_MS] with no new screen, scroll or press on its panel.
 *
 * Its outlines sit in a window that never takes touches or focus, like the
 * agent pointer's ([AgentPointer]). Only the panel takes touches, and Pick
 * puts up a tinted layer over the whole screen for one tap, then takes it away.
 * Everything here runs on the main thread except the reads.
 */
internal object DevInspector {
    /** The events the service listens to while Inspect is on. */
    const val EVENTS = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
        AccessibilityEvent.TYPE_WINDOWS_CHANGED or
        AccessibilityEvent.TYPE_VIEW_SCROLLED

    /** At most two reads a second. */
    private const val READ_GAP_MS = 500L
    /** Off by itself after this long with no change on the screen and no press on the panel. */
    private const val IDLE_MS = 10 * 60_000L
    private const val IDLE_LOOK_MS = 60_000L
    private const val TAG = "DevInspector"

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile private var on = false
    val active: Boolean get() = on

    private var host: PhoneControlService? = null
    private var outlines: DevInspectorView? = null
    private var panel: Panel? = null
    private var pickLayer: View? = null
    private var snap: Snap? = null
    /** Why nothing is drawn: not a test app, or the screen couldn't be read. */
    private var away: String = DevInspectRules.NOT_TEST_APP
    /** The selected element, as last read, so it is found again after the screen changes. */
    private var selected: AgentNode? = null
    private var listing = false
    /** The issues the panel's list shows now. */
    private var listed: List<DevA11yChecks.Issue>? = null
    private var reading = false
    private var again = false
    private var lastReadAt = 0L
    @Volatile private var lastChange = 0L
    /** Counts starts, so a read that ends after Close or a new start is dropped. */
    private var generation = 0

    /** One read of a test app's screen, kept to its own windows. */
    private class Snap(
        val app: String,
        val nodes: List<AgentNode>,
        val shown: List<AgentTree.Kept>,
        val issues: List<DevA11yChecks.Issue>,
        val density: Float,
        val cut: Boolean,
        val web: Boolean,
    ) {
        val issueRaws: Set<Int> = issues.mapTo(HashSet()) { it.raw }
    }

    // ---- on and off -------------------------------------------------------------

    /**
     * Turns Inspect on, and opens [pkg] when given (a test app's sheet). False,
     * with a toast saying why, when Dev Mode is off or the screen can't be read.
     */
    fun start(context: Context, pkg: String? = null): Boolean {
        val app = context.applicationContext
        val service = PhoneControlService.running
        val why = when {
            !BuildConfig.PHONE_SYNC_FULL || !DevMode.enabled(app) -> "Turn on Dev Mode in Settings > Labs first."
            service == null -> "Turn on CalmOS in Android's Accessibility settings first: Inspect reads the screen through it."
            !AgentScreen.canRead(service) -> "Turn CalmOS off and on again in Android's Accessibility settings, so Inspect can read the screen."
            else -> null
        }
        if (why != null || service == null) {
            Toast.makeText(app, why.orEmpty(), Toast.LENGTH_LONG).show()
            return false
        }
        main.post {
            if (!on || host !== service) {
                tearDown()
                on = true
                generation++
                host = service
                show(service)
                service.refreshEvents()
            }
            touched()
            schedule()
            main.removeCallbacks(idleLook)
            main.postDelayed(idleLook, IDLE_LOOK_MS)
        }
        if (pkg != null) {
            val launch = app.packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) runCatching { app.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        return true
    }

    /** Turns Inspect off and takes its windows away. Any thread. */
    fun stop() {
        main.post {
            if (!on) return@post
            val service = host
            tearDown()
            service?.refreshEvents()
        }
    }

    /** The service is going (Accessibility turned off, or CalmOS updating): Inspect's windows go with it. */
    fun serviceGone(service: PhoneControlService) {
        main.post { if (host === service) tearDown() }
    }

    private fun tearDown() {
        on = false
        generation++
        main.removeCallbacks(readNow)
        main.removeCallbacks(idleLook)
        val service = host
        val wm = service?.getSystemService(WindowManager::class.java)
        listOfNotNull(pickLayer, panel?.root, outlines).forEach { view -> runCatching { wm?.removeView(view) } }
        pickLayer = null
        panel = null
        outlines = null
        host = null
        snap = null
        selected = null
        tappedIssue = null
        listing = false
        listed = null
        reading = false
        again = false
    }

    private val idleLook = object : Runnable {
        override fun run() {
            if (!on) return
            if (SystemClock.uptimeMillis() - lastChange >= IDLE_MS) {
                stop()
                return
            }
            main.postDelayed(this, IDLE_LOOK_MS)
        }
    }

    private fun touched() {
        lastChange = SystemClock.uptimeMillis()
    }

    // ---- reading ----------------------------------------------------------------

    /** A change on the screen, from the service's events (main thread). */
    fun onEvent(service: PhoneControlService, event: AccessibilityEvent) {
        if (!on || service !== host) return
        val pkg = event.packageName?.toString()
        // Inspect's own windows change as it draws: those never count.
        if (pkg == service.packageName) return
        // An agent's test display has its own reading; only the phone's screen keeps Inspect on.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && event.displayId != Display.DEFAULT_DISPLAY) return
        // A new screen or a scroll keeps it on; a clock ticking or a spinner turning doesn't.
        if (pkg != null && event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) touched()
        schedule()
    }

    private fun schedule() {
        if (!on) return
        if (reading) {
            again = true
            return
        }
        main.removeCallbacks(readNow)
        val wait = (lastReadAt + READ_GAP_MS - SystemClock.uptimeMillis()).coerceAtLeast(0)
        main.postDelayed(readNow, wait)
    }

    private val readNow = Runnable { read() }

    private fun read() {
        val service = host ?: return
        if (!on) return
        // The service went away (Accessibility turned off): Inspect goes with it.
        if (PhoneControlService.running !== service) {
            tearDown()
            return
        }
        reading = true
        val started = generation
        val apps = Prefs(service).devApps
        scope.launch {
            val result = runCatching { load(service, apps) }
            withContext(Dispatchers.Main) {
                if (started != generation) {
                    // Closed during this read, whose last nodes may have turned the service's extra events on again.
                    service.refreshEvents()
                    return@withContext
                }
                reading = false
                lastReadAt = SystemClock.uptimeMillis()
                result.onSuccess { (next, why) ->
                    snap = next
                    away = why ?: DevInspectRules.NOT_TEST_APP
                }.onFailure { error ->
                    snap = null
                    away = (error as? LinkError)?.message ?: DevInspectRules.NOT_TEST_APP
                    if (error !is LinkError) android.util.Log.w(TAG, "Inspect couldn't read the screen", error)
                }
                if (snap == null) {
                    // Nothing open over another app: the one-tap layer goes too.
                    removePick()
                }
                render()
                if (again) {
                    again = false
                    schedule()
                }
            }
        }
    }

    /** The test app's screen, or null with why when the app in front isn't one. Off the main thread. */
    private suspend fun load(service: PhoneControlService, apps: Set<String>): Pair<Snap?, String?> {
        val front = AgentScreen.foreground(service) ?: return null to null
        // Only a test app is read at all; any other app, CalmOS's own screens included, is left alone.
        if (front !in apps || front == service.packageName) return null to null
        val reading = AgentScreen.read(service, service, false, -1)
        if (reading.pkg !in apps) return null to null
        val density = service.resources.displayMetrics.density
        val inApp = reading.nodes.indices.filter { DevInspectRules.inApps(reading.nodes, reading.windowPkgs, it, apps) }.toHashSet()
        // Every view on the screen, layout containers too: their boxes are what a layout check is about.
        val all = AgentTree.flatten(reading.nodes, reading.w, reading.h, all = true, cap = DevInspectRules.MAX_SHOWN)
        val shown = all.filter { it.raw in inApp }
        val issues = issues(reading, density, apps)
        val cut = reading.nodes.size >= DevInspectRules.MAX_SHOWN
        return Snap(reading.app, reading.nodes, shown, issues, density, cut, DevInspectRules.hasWeb(reading.nodes)) to null
    }

    /**
     * The check's problems in [reading], kept to the windows of [apps]: a view
     * another view labels (android:labelFor) has a label, which only the live
     * view can say, so those are asked of Android here.
     */
    private fun issues(reading: AgentScreen.Reading, density: Float, apps: Set<String>): List<DevA11yChecks.Issue> {
        val nodes = reading.nodes
        val found = DevA11yChecks.check(nodes, reading.w, reading.h, density, hintsKnown = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            .filter { DevInspectRules.inApps(nodes, reading.windowPkgs, it.raw, apps) }
        val keptOf = HashMap<Int, Int>(reading.kept.size * 2)
        reading.kept.forEach { keptOf[it.raw] = it.i }
        val labelled = HashSet<Int>()
        for (issue in found) {
            if (issue.rule != DevA11yChecks.Rule.NO_LABEL && issue.rule != DevA11yChecks.Rule.FIELD_NO_LABEL) continue
            val handle = keptOf[issue.raw]?.let { reading.handle(it) } ?: continue
            val by = runCatching { handle.labeledBy }.getOrNull() ?: continue
            labelled += issue.raw
            by.release()
        }
        // The label answers only the missing-label finding; a small target stays one.
        return found.filterNot { it.raw in labelled && (it.rule == DevA11yChecks.Rule.NO_LABEL || it.rule == DevA11yChecks.Rule.FIELD_NO_LABEL) }
    }

    /**
     * `dev.inspect`: the screen an agent's request acts on (the phone's, or its
     * run's test display), with the check's problems numbered as read_screen
     * numbers its elements. Every read's limits hold: payment, banking and
     * locked apps are refused, password fields never read.
     */
    suspend fun inspect(context: Context, service: PhoneControlService): JSONObject {
        val reading = AgentScreen.read(context, service, false, -1)
        val density = service.resources.displayMetrics.density
        val issues = issues(reading, density, setOf(reading.pkg))
        val out = JSONObject()
            .put("pkg", reading.pkg)
            .put("app", reading.app)
            .put("w", reading.w)
            .put("h", reading.h)
            .put("density", density.toDouble())
            .put("nodes", AgentTree.nodesJson(reading.nodes, reading.kept))
            .put("issues", DevA11yChecks.issuesJson(reading.nodes, reading.kept, issues))
        if (!reading.title.isNullOrBlank() && reading.title != reading.app) out.put("activity", reading.title)
        if (reading.nodes.size >= DevInspectRules.MAX_SHOWN) out.put("cut", true)
        if (DevInspectRules.hasWeb(reading.nodes)) out.put("web", true)
        return out
    }

    // ---- what shows -------------------------------------------------------------

    /** The selected element on [s]: the same view where it was, else the one view like it that moved. */
    private fun selectedIndex(s: Snap): Int? {
        val old = selected ?: return null
        s.shown.indices.firstOrNull {
            val n = s.nodes[s.shown[it].raw]
            AgentTree.same(old, n) && n.l == old.l && n.t == old.t && n.r == old.r && n.b == old.b
        }?.let { return it }
        val at = AgentTree.relocate(old, s.nodes, s.shown) ?: return null
        return s.shown.indexOfFirst { it.i == at }.takeIf { it >= 0 }
    }

    /** An issue picked from the list whose own view has no box: shown with the nearest view around it that has one. */
    private var tappedIssue: DevA11yChecks.Issue? = null

    private fun select(s: Snap, at: Int?, issue: DevA11yChecks.Issue? = null) {
        selected = at?.let { s.nodes[s.shown[it].raw] }
        tappedIssue = issue?.takeIf { at != null && s.shown[at].raw != it.raw }
        listing = false
        render()
    }

    private fun render() {
        val p = panel ?: return
        val view = outlines
        val s = snap
        if (s == null) {
            view?.clear()
            p.head.text = away
            p.body.text = "Open a test app to see its elements. Test apps are listed under Settings > Labs > Dev Mode."
            p.body.visibility = View.VISIBLE
            p.list.removeAllViews()
            listed = null
            p.list.visibility = View.GONE
            p.copy.visibility = View.GONE
            p.enable(false)
            return
        }
        p.enable(true)
        val at = selectedIndex(s)
        val boxes = s.shown.map { DevInspectorView.Box(it.l, it.t, it.r, it.b, it.raw in s.issueRaws) }
        val pick = at?.let { boxes[it] }
        val pickRaw = at?.let { s.shown[it].raw }
        view?.show(boxes, pick, pickRaw?.let { DevInspectRules.tag(s.nodes[it]) })
        p.head.text = "${s.app} · ${DevA11yChecks.summary(s.issues.size)}"
        if (!listing) {
            p.list.removeAllViews()
            listed = null
        }
        when {
            listing -> {
                p.body.text = if (s.issues.isEmpty()) DevA11yChecks.summary(0) else "Tap one to select it."
                p.body.visibility = View.VISIBLE
                p.list.visibility = View.VISIBLE
                // Built again only when the issues change, so a read twice a second doesn't move the list under a finger.
                if (listed != s.issues) {
                    listed = s.issues
                    p.list.removeAllViews()
                    for (issue in s.issues) {
                        p.list.addView(p.row("${issue.rule.title}: ${issue.text}") {
                            touched()
                            // Nothing on the screen to outline (a drawer moved aside): the list stays open.
                            snap?.let { now -> DevInspectRules.shownFor(now.nodes, now.shown, issue.raw)?.let { at -> select(now, at, issue) } }
                        })
                    }
                }
                p.copy.visibility = View.GONE
            }
            pickRaw != null -> {
                val inside = tappedIssue?.let { "Inside it: ${it.rule.title}: ${it.text}" }
                p.body.text = (DevInspectRules.details(s.nodes, pickRaw, s.density, s.issues) + listOfNotNull(inside)).joinToString("\n")
                p.body.visibility = View.VISIBLE
                p.list.visibility = View.GONE
                val id = s.nodes[pickRaw].id
                p.copy.visibility = if (id != null) View.VISIBLE else View.GONE
                p.copy.setOnClickListener {
                    touched()
                    copy(p.root.context, id ?: return@setOnClickListener)
                }
            }
            else -> {
                val notes = listOfNotNull(
                    "${s.shown.size} elements. Press Pick, then tap one; or Next.",
                    DevInspectRules.CUT.takeIf { s.cut },
                    DevInspectRules.WEB.takeIf { s.web },
                )
                p.body.text = notes.joinToString("\n")
                p.body.visibility = View.VISIBLE
                p.list.visibility = View.GONE
                p.copy.visibility = View.GONE
            }
        }
    }

    private fun copy(context: Context, id: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        runCatching { clipboard.setPrimaryClip(ClipData.newPlainText("id", id)) }
        Toast.makeText(context, "Copied $id", Toast.LENGTH_SHORT).show()
    }

    private fun step(by: Int) {
        touched()
        val s = snap ?: return
        if (s.shown.isEmpty()) return
        val at = selectedIndex(s)
        val next = when {
            at == null -> if (by > 0) 0 else s.shown.lastIndex
            else -> Math.floorMod(at + by, s.shown.size)
        }
        select(s, next)
    }

    // ---- windows ----------------------------------------------------------------

    private fun show(service: PhoneControlService) {
        val wm = service.getSystemService(WindowManager::class.java) ?: return
        val view = DevInspectorView(service)
        if (runCatching { wm.addView(view, outlineParams()) }.isSuccess) outlines = view
        val p = Panel(service)
        if (runCatching { wm.addView(p.root, p.params) }.isSuccess) panel = p
        render()
    }

    /** Pick: a tinted layer over the whole screen takes one tap, selects what is under it and goes away. */
    @SuppressLint("ClickableViewAccessibility")
    private fun startPick() {
        touched()
        val service = host ?: return
        if (snap == null || pickLayer != null) return
        val wm = service.getSystemService(WindowManager::class.java) ?: return
        val layer = TextView(service).apply {
            setBackgroundColor(Color.argb(77, 33, 150, 243))
            text = "Tap an element"
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_UP -> {
                        val x = event.rawX.toInt()
                        val y = event.rawY.toInt()
                        // Taken away once this touch is handled: the one tap is all it takes.
                        main.post { removePick() }
                        touched()
                        snap?.let { s -> select(s, DevInspectRules.pick(s.nodes, s.shown, x, y)) }
                    }
                    MotionEvent.ACTION_CANCEL -> main.post { removePick() }
                }
                true
            }
        }
        if (runCatching { wm.addView(layer, pickParams()) }.isSuccess) pickLayer = layer
    }

    private fun removePick() {
        val layer = pickLayer ?: return
        pickLayer = null
        runCatching { host?.getSystemService(WindowManager::class.java)?.removeView(layer) }
    }

    /** The whole screen, drawn over every app but never touched or focused, as the agent pointer's window. */
    private fun outlineParams(): WindowManager.LayoutParams = fullScreen(
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
        "CalmOS Inspect",
    )

    /** The one-tap layer: the whole screen, takes touches, never focus. */
    private fun pickParams(): WindowManager.LayoutParams = fullScreen(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, "CalmOS Inspect pick")

    private fun fullScreen(flags: Int, name: String): WindowManager.LayoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        flags or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = name
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    /** The small floating panel: what is selected, and Pick, Previous, Next, Issues and Close. Its top strip drags it up and down. */
    private class Panel(context: Context) {
        private val dp = context.resources.displayMetrics.density
        private fun px(v: Int) = (v * dp).toInt()

        val head = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 2
            setPadding(0, 0, 0, px(4))
        }
        val body = TextView(context).apply {
            setTextColor(Color.argb(230, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextIsSelectable(false)
        }
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        private val maxScroll = (context.resources.displayMetrics.heightPixels * 0.32f).toInt()
        private val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxScroll, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(body)
                addView(list)
            })
        }
        val copy = button(context, "Copy id")
        private val buttons = listOf(
            button(context, "Pick") { startPick() },
            button(context, "Previous") { step(-1) },
            button(context, "Next") { step(1) },
            button(context, "Issues") {
                touched()
                listing = !listing
                render()
            },
        )
        private val close = button(context, "Close") { stop() }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = px(14).toFloat()
                setColor(Color.argb(235, 28, 28, 30))
            }
            setPadding(px(12), px(10), px(12), px(10))
            addView(head)
            addView(scroll)
            addView(copy, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, px(8), 0, 0)
                (buttons + close).forEach { b ->
                    addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = px(4) })
                }
            })
        }

        val params = WindowManager.LayoutParams(
            minOf(context.resources.displayMetrics.widthPixels - px(24), px(380)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = px(96)
            title = "CalmOS Inspect panel"
        }

        init {
            drag(context)
            copy.visibility = View.GONE
        }

        fun enable(on: Boolean) {
            buttons.forEach {
                it.isEnabled = on
                it.alpha = if (on) 1f else 0.4f
            }
        }

        fun row(text: String, onClick: () -> Unit): TextView = TextView(root.context).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, px(6), 0, px(6))
            setOnClickListener { onClick() }
        }

        private fun button(context: Context, label: String, onClick: (() -> Unit)? = null): TextView = TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            maxLines = 1
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(px(4), px(8), px(4), px(8))
            background = GradientDrawable().apply {
                cornerRadius = px(10).toFloat()
                setColor(Color.argb(60, 255, 255, 255))
            }
            if (onClick != null) setOnClickListener { onClick() }
        }

        /** The heading moves the panel up and down the screen, out of the way of what is inspected. */
        @SuppressLint("ClickableViewAccessibility")
        private fun drag(context: Context) {
            var downY = 0f
            var startY = 0
            head.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downY = event.rawY
                        startY = params.y
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val most = context.resources.displayMetrics.heightPixels - px(120)
                        params.y = (startY - (event.rawY - downY)).toInt().coerceIn(0, most.coerceAtLeast(0))
                        runCatching { context.getSystemService(WindowManager::class.java)?.updateViewLayout(root, params) }
                    }
                }
                true
            }
        }
    }
}

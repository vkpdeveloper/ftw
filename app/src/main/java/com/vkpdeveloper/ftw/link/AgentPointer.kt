package com.vkpdeveloper.ftw.link

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * Settings > Labs > Show pointer (full build, off until turned on): while an
 * AI agent uses the phone, a small pointer in the agent's colour glides to
 * wherever it taps, swipes, scrolls or types ([AgentPointerView]).
 *
 * It is a window of CalmOS's one accessibility service
 * ([PhoneControlService]), an accessibility overlay that never takes a touch
 * or the focus, so the person's own taps and the agent's go straight through.
 * It comes when an agent starts and goes when the last one ends or is
 * stopped. While the agent waits on the person (an Allow question, or a step
 * that is theirs, such as a password), it steps aside, and comes back when the
 * agent acts again. It is left out of the agent's screen reads (overlays
 * never count, [AgentTree.pickWindows]) and hidden for the moment a
 * screenshot is taken ([outOfShot]).
 *
 * Nothing runs with the switch off or no agent working; the pointer draws
 * only while it moves ([AgentPointerView]). Calls come from any thread; the
 * window is changed on the main thread.
 */
internal object AgentPointer {
    private val main = Handler(Looper.getMainLooper())
    private val syncNow = Runnable { sync() }

    @Volatile private var appContext: Context? = null
    /** Agents use the phone now ([LinkAgent]). */
    @Volatile private var agentsOn = false
    /** Allow questions up now; questions come from several request threads at once. */
    private val asks = AtomicInteger(0)
    /** Show pointer's switch, as last read. */
    @Volatile private var switchOn = false
    /** A step handed to the person, until it ends or the agent acts again. */
    @Volatile private var stepShown = false
    /** The pointer is up and takes steps. */
    @Volatile private var live = false
    @Volatile private var color = AgentPointerRules.DEFAULT_COLOR

    // Main thread only, except [host], read to see the service changed.
    private var view: AgentPointerView? = null
    @Volatile private var host: PhoneControlService? = null
    /** Where the pointer was when it last stepped aside, in screen pixels, so it comes back there. */
    private var lastAt: Pair<Float, Float>? = null
    private var shotHides = 0

    /**
     * Steps are worth working out: an agent works with the switch on. The
     * pointer itself may still be on its way up (shown on the main thread
     * just before the step gets there) or stepped aside, where steps drop.
     */
    val showing: Boolean get() = agentsOn && switchOn && !DevDisplay.onTestDisplay

    /** Show pointer, in Settings > Labs. */
    fun enabled(context: Context): Boolean = BuildConfig.PHONE_SYNC_FULL && Prefs(context).agentPointer

    /** Agents now use the phone ([on]), or none does any more ([LinkAgent]). */
    fun agents(context: Context, on: Boolean) {
        appContext = context.applicationContext
        if (agentsOn == on) return
        if (on) switchOn = enabled(context)
        agentsOn = on
        if (!on) {
            asks.set(0)
            stepShown = false
        }
        main.post(syncNow)
    }

    /** The switch changed: a pointer comes while an agent works, or goes. */
    fun settingChanged(context: Context) {
        appContext = context.applicationContext
        switchOn = enabled(context)
        main.post(syncNow)
    }

    /** An Allow question is up ([on]) or answered ([AgentActivity.asking]). */
    fun asking(on: Boolean) {
        asks.updateAndGet { (it + if (on) 1 else -1).coerceAtLeast(0) }
        if (agentsOn) main.post(syncNow)
    }

    /** A step is the person's ([on]), or it ended ([AgentActivity.step]). */
    fun step(on: Boolean) {
        stepShown = on
        if (agentsOn) main.post(syncNow)
    }

    /** [agent] on [fingerprint]'s computer acts now: the pointer takes its colour, and a step handed to the person is behind it. */
    fun actor(fingerprint: String, agent: String) {
        if (!agentsOn) return
        val next = AgentPointerRules.color(AgentActivity.markOf(fingerprint, agent))
        val wasStep = stepShown
        stepShown = false
        if (next != color) {
            color = next
            main.post { view?.setColor(next) }
        }
        // Back from the person's step, or the service came (or came back) after the agent started.
        if (wasStep || !live || host !== PhoneControlService.running) main.post(syncNow)
    }

    /** A tap (or long press) at (x, y) in screen pixels. */
    fun tap(x: Int, y: Int, long: Boolean = false) = play(AgentPointerView.Step.Tap(x.toFloat(), y.toFloat(), long))

    /** A tap on [node]'s middle. */
    fun tap(node: AccessibilityNodeInfo?, long: Boolean = false) {
        if (!showing) return
        middle(node)?.let { (x, y) -> play(AgentPointerView.Step.Tap(x, y, long)) }
    }

    /** Typing into [node], or where the pointer is when there's no field to point at. */
    fun type(node: AccessibilityNodeInfo?) {
        if (!showing) return
        middle(node)?.let { (x, y) -> play(AgentPointerView.Step.Type(x, y)) }
    }

    /** Over [node], without touching it, as for a picker it sets. */
    fun over(node: AccessibilityNodeInfo?) {
        if (!showing) return
        middle(node)?.let { (x, y) -> play(AgentPointerView.Step.Move(x, y)) }
    }

    /** A gesture the agent plays: a press is a tap, a drag follows its path. */
    fun gesture(plan: LinkControl.Plan) {
        if (!showing) return
        when (plan) {
            is LinkControl.Plan.Press -> play(AgentPointerView.Step.Tap(plan.at.x, plan.at.y, plan.ms >= LONG_MS))
            is LinkControl.Plan.Drag -> drag(plan.path, plan.holdMs + plan.moveMs)
        }
    }

    /** A swipe or scroll along [path] over [ms]. */
    fun drag(path: List<LinkControl.Px>, ms: Long) {
        if (!showing || path.isEmpty()) return
        val points = if (path.size == 1) path + path else path
        val flat = FloatArray(points.size * 2)
        points.forEachIndexed { i, p ->
            flat[2 * i] = p.x
            flat[2 * i + 1] = p.y
        }
        play(AgentPointerView.Step.Drag(flat, ms))
    }

    /** A scroll done by the list itself, shown as the swipe that would have done it: x1, y1, x2, y2 ([AgentTree.scrollSwipe]). */
    fun swipe(line: IntArray, ms: Long) {
        if (!showing || line.size < 4) return
        drag(listOf(LinkControl.Px(line[0].toFloat(), line[1].toFloat()), LinkControl.Px(line[2].toFloat(), line[3].toFloat())), ms)
    }

    /**
     * Queued on the main thread behind any show that [actor] posted, so the
     * first step after the pointer comes back is drawn, not dropped.
     */
    private fun play(step: AgentPointerView.Step) {
        if (!showing) return
        main.post { if (live) view?.play(step) }
    }

    private fun middle(node: AccessibilityNodeInfo?): Pair<Float, Float>? {
        node ?: return null
        val r = Rect()
        runCatching { node.getBoundsInScreen(r) }.getOrNull() ?: return null
        if (r.isEmpty) return null
        return r.exactCenterX() to r.exactCenterY()
    }

    /**
     * Runs [block] (a screenshot) with the pointer hidden, so the agent sees
     * the screen and not its own pointer. Costs two frames, and only while
     * the pointer is up.
     */
    suspend fun <T> outOfShot(block: suspend () -> T): T {
        if (!live) return block()
        withContext(Dispatchers.Main) {
            shotHides++
            view?.visibility = View.INVISIBLE
            withTimeoutOrNull(SHOT_HIDE_MS) { frames(2) }
        }
        try {
            return block()
        } finally {
            main.post {
                shotHides = (shotHides - 1).coerceAtLeast(0)
                if (shotHides == 0) view?.visibility = View.VISIBLE
            }
        }
    }

    private suspend fun frames(count: Int) {
        repeat(count) {
            suspendCancellableCoroutine { done ->
                Choreographer.getInstance().postFrameCallback { if (done.isActive) done.resume(Unit) }
            }
        }
    }

    // ---- the window -----------------------------------------------------------

    /** Main thread: the pointer is up exactly while it should be. */
    private fun sync() {
        val context = appContext
        val service = PhoneControlService.running
        val want = context != null && agentsOn && enabled(context) && asks.get() == 0 && !stepShown && service != null
        if (want) show(service!!) else hide(forget = !agentsOn || context == null || !enabled(context))
    }

    private fun show(service: PhoneControlService) {
        val current = view
        if (current != null && host === service) {
            current.animate().cancel()
            current.animate().alpha(1f).setDuration(AgentPointerRules.FADE_MS).start()
            live = true
            return
        }
        if (current != null) remove(current)
        val pointer = AgentPointerView(service).apply {
            alpha = 0f
            setColor(color)
            lastAt?.let { (x, y) -> placeAt(x, y) }
        }
        val added = runCatching { service.getSystemService(WindowManager::class.java).addView(pointer, params()) }
        if (added.isFailure) {
            android.util.Log.w(TAG, "Could not show the agent pointer", added.exceptionOrNull())
            return
        }
        view = pointer
        host = service
        live = true
        pointer.appear()
        pointer.animate().alpha(1f).setDuration(AgentPointerRules.FADE_MS).start()
    }

    /** Fades the pointer out and takes its window away; [forget] drops where it was, as when the agents are done. */
    private fun hide(forget: Boolean) {
        live = false
        val current = view
        if (forget) lastAt = null
        if (current == null) return
        if (!forget) current.screenPosition()?.let { lastAt = it }
        current.clear()
        current.animate().cancel()
        current.animate().alpha(0f).setDuration(AgentPointerRules.FADE_MS).withEndAction {
            // Shown again meanwhile: it stays.
            if (view === current && !live) remove(current)
        }.start()
    }

    private fun remove(current: AgentPointerView) {
        val service = host
        if (view === current) {
            view = null
            host = null
        }
        runCatching { (service ?: current.context).getSystemService(WindowManager::class.java).removeView(current) }
    }

    /**
     * The whole screen, as an accessibility overlay: drawn over every app, the
     * keyboard and the shade, but never touched or focused, so every touch
     * goes to what is under it.
     */
    private fun params(): WindowManager.LayoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "CalmOS agent pointer"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private const val TAG = "AgentPointer"
    /** A press this long or longer shows as a long press. */
    private const val LONG_MS = 400L
    private const val SHOT_HIDE_MS = 80L
}

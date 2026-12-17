package com.vkpdeveloper.ftw.link

import android.content.Context
import android.graphics.Bitmap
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * Settings > Labs > Show pointer (full build, off until turned on): while an
 * AI agent uses the phone, a small pointer in the agent's colour glides to
 * wherever it taps, swipes, scrolls or types, and gets there first: the
 * action happens as it lands ([lead]). It also shows the work that isn't a
 * touch (a screenshot, reading the screen, back and home, an app opening, a
 * wait) and draws the agent's marks ([AgentPointerView]).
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
    /** Waits under way ([waiting]), so a pointer that comes back mid-wait shows its dots. */
    private var waits = 0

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

    // ---- steps -----------------------------------------------------------------
    //
    // The pointer leads: an action's step returns once the pointer is where the
    // action happens, and the caller acts then, so the press, drag or typing
    // plays with the real thing instead of after it. Each wait is capped, and
    // nothing waits while the pointer isn't up.

    /** A tap (or long press) on [node]'s middle: returns as the pointer lands there, for the tap to happen with its press. */
    suspend fun tap(node: AccessibilityNodeInfo?, long: Boolean = false) {
        if (!showing) return
        val (x, y) = middle(node) ?: return
        lead(AgentPointerView.Step.Tap(x, y, long))
    }

    /** Typing into [node]: returns as the pointer lands on it, for the text to go in with its key pulses. */
    suspend fun type(node: AccessibilityNodeInfo?) {
        if (!showing) return
        val (x, y) = middle(node) ?: return
        lead(AgentPointerView.Step.Type(x, y, AgentPointerRules.KEY_PULSES))
    }

    /** One key pressed in [node], or where the pointer is when there's no field to point at. */
    suspend fun key(node: AccessibilityNodeInfo?) {
        if (!showing) return
        val at = middle(node)
        lead(AgentPointerView.Step.Type(at?.first ?: Float.NaN, at?.second ?: Float.NaN, 1))
    }

    /** Over [node], without touching it, as for a picker it sets. */
    suspend fun over(node: AccessibilityNodeInfo?) {
        if (!showing) return
        val (x, y) = middle(node) ?: return
        lead(AgentPointerView.Step.Move(x, y))
    }

    /** Over (x, y) in screen pixels, as where a scroll starts. */
    suspend fun over(x: Int, y: Int) = lead(AgentPointerView.Step.Move(x.toFloat(), y.toFloat()))

    /**
     * A gesture the agent plays: a press is a tap, a drag follows its path.
     * Returns as the pointer lands at its start; the gesture is played then,
     * and the pointer's drag keeps its timing.
     */
    suspend fun gesture(plan: LinkControl.Plan) {
        if (!showing) return
        when (plan) {
            is LinkControl.Plan.Press -> lead(AgentPointerView.Step.Tap(plan.at.x, plan.at.y, plan.ms >= LONG_MS))
            is LinkControl.Plan.Drag -> {
                if (plan.path.isEmpty()) return
                val points = if (plan.path.size == 1) plan.path + plan.path else plan.path
                val flat = FloatArray(points.size * 2)
                points.forEachIndexed { i, p ->
                    flat[2 * i] = p.x
                    flat[2 * i + 1] = p.y
                }
                lead(AgentPointerView.Step.Drag(flat, plan.holdMs, plan.moveMs))
            }
        }
    }

    /**
     * A scroll done by the list itself, shown as the swipe that would have
     * done it: x1, y1, x2, y2 ([AgentTree.scrollSwipe]), with the pointer
     * already at its start ([over]).
     */
    fun swipe(line: IntArray, ms: Long) {
        if (line.size < 4) return
        play(AgentPointerView.Step.Drag(floatArrayOf(line[0].toFloat(), line[1].toFloat(), line[2].toFloat(), line[3].toFloat()), 0L, ms))
    }

    /**
     * A `nav` (back, home, recents, notifications, quick settings), shown as
     * the system gesture it stands for. Returns when the action should fire:
     * as back, home or recents let go, or as the shade starts down.
     */
    suspend fun nav(nav: String) {
        lead(AgentPointerView.Step.Nav(nav), AgentPointerRules.leadCapMs(AgentPointerRules.navLeadMs(nav)))
    }

    /** The agent reads the screen: the pointer reads down it, line by line. Never waited on. */
    fun reading() = play(AgentPointerView.Step.Read())

    /** An app opens: a window grows out of the pointer. Never waited on. */
    fun opening() {
        if (!showing) return
        main.post { if (live) view?.launch() }
    }

    /** An action failed: the pointer shakes where it is. Never waited on. */
    fun shake() {
        if (!showing) return
        main.post { if (live) view?.shake() }
    }

    /** Runs [block] (a wait) with three still dots beside the pointer. */
    suspend fun <T> waiting(block: suspend () -> T): T {
        if (!showing) return block()
        main.post {
            waits++
            view?.waiting(true)
        }
        try {
            return block()
        } finally {
            main.post {
                waits = (waits - 1).coerceAtLeast(0)
                if (waits == 0) view?.waiting(false)
            }
        }
    }

    /** How a [draw] went. */
    enum class Drawn {
        /** Every mark is drawn. */
        DONE,
        /** The pointer isn't up to draw: Show pointer off, or stepped aside for the person. */
        NOT_UP,
        /** Another agent's action cleared the drawing before the last mark was done. */
        CUT,
        /** The pointer didn't get through the marks in time. */
        STALLED,
    }

    /**
     * The pointer draws [marks] one after another ([AgentMark]) and they stay,
     * until [clearMarks] or until it steps aside. Returns once they are all
     * drawn, or why they aren't.
     */
    suspend fun draw(marks: List<AgentMark>): Drawn {
        if (!showing) return Drawn.NOT_UP
        if (marks.isEmpty()) return Drawn.DONE
        val steps = marks.map { AgentPointerView.Step.Draw(it) }
        val done = CompletableDeferred<Boolean>()
        steps.last().ready = done
        main.post {
            val pointer = view
            if (live && pointer != null) steps.forEach { pointer.play(it) } else done.complete(false)
        }
        val drawn = withTimeoutOrNull(AgentPointerRules.drawCapMs(marks.map { it.drawMs })) { done.await() }
        return when {
            drawn == true -> Drawn.DONE
            !live -> Drawn.NOT_UP
            drawn == false -> Drawn.CUT
            else -> Drawn.STALLED
        }
    }

    /** The marks fade away, as when the agent acts again or asks to clear them; any clear set by [clearMarksAfter] is off. */
    fun clearMarks() {
        main.removeCallbacks(clearLater)
        if (!showing) return
        main.post { view?.clearMarks() }
    }

    private val clearLater = Runnable { clearMarks() }

    /**
     * What is drawn clears by itself in [ms], counted from now (once the
     * pointer has drawn it), or stays until [clearMarks] when [ms] is 0. A
     * later draw sets its own time, for everything drawn.
     */
    fun clearMarksAfter(ms: Long) {
        main.removeCallbacks(clearLater)
        if (ms > 0) main.postDelayed(clearLater, ms)
    }

    /**
     * Queued on the main thread behind any show that [actor] posted, so the
     * first step after the pointer comes back is drawn, not dropped.
     */
    private fun play(step: AgentPointerView.Step) {
        if (!showing) return
        main.post { if (live) view?.play(step) }
    }

    /**
     * Plays [step] and waits until the caller should act ([AgentPointerView.Step.ready]),
     * at most [capMs], so a stalled pointer never holds the agent. At once when
     * the pointer isn't up: switched off, no agent, stepped aside, or not shown.
     */
    private suspend fun lead(step: AgentPointerView.Step, capMs: Long = AgentPointerRules.leadCapMs()) {
        if (!showing) return
        val ready = CompletableDeferred<Boolean>()
        step.ready = ready
        main.post {
            val pointer = view
            if (live && pointer != null) pointer.play(step) else ready.complete(false)
        }
        withTimeoutOrNull(capMs) { ready.await() }
    }

    private fun middle(node: AccessibilityNodeInfo?): Pair<Float, Float>? {
        node ?: return null
        val r = Rect()
        runCatching { node.getBoundsInScreen(r) }.getOrNull() ?: return null
        if (r.isEmpty) return null
        return r.exactCenterX() to r.exactCenterY()
    }

    /**
     * Takes a screenshot with [take] with the pointer hidden, so the agent
     * sees the screen and not its own pointer. While the pointer is up it
     * first turns into a viewfinder framing the screen ([AgentPointerRules.SHOT_FRAME_MS]),
     * then hides for two frames and the shot, and afterwards takes a small copy
     * of the shot back in. Costs nothing while the pointer isn't up.
     */
    suspend fun outOfShot(take: suspend () -> Bitmap): Bitmap {
        if (!live) return take()
        lead(AgentPointerView.Step.Shot(), AgentPointerRules.SHOT_FRAME_MS + AgentPointerRules.LEAD_SLACK_MS)
        withContext(Dispatchers.Main) {
            shotHides++
            view?.visibility = View.INVISIBLE
            withTimeoutOrNull(SHOT_HIDE_MS) { frames(2) }
        }
        var small: Bitmap? = null
        try {
            return take().also { shot -> if (live) small = smaller(shot) }
        } finally {
            val back = small
            main.post {
                shotHides = (shotHides - 1).coerceAtLeast(0)
                if (shotHides == 0) view?.visibility = View.VISIBLE
                // The shot goes back into the pointer; with none, the viewfinder just closes.
                view?.shown(back)
            }
        }
    }

    /** A copy of [shot] [AgentPointerRules.THUMB_SHRINK] times smaller, made before the caller recycles it; null without the memory for it. */
    private fun smaller(shot: Bitmap): Bitmap? = runCatching {
        val k = AgentPointerRules.THUMB_SHRINK
        Bitmap.createScaledBitmap(shot, (shot.width / k).coerceAtLeast(1), (shot.height / k).coerceAtLeast(1), true)
    }.getOrNull()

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
        if (current != null) {
            current.clear()
            remove(current)
        }
        val pointer = AgentPointerView(service).apply {
            alpha = 0f
            setColor(color)
            lastAt?.let { (x, y) -> placeAt(x, y) }
            waiting(waits > 0)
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

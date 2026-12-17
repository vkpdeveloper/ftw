package com.vkpdeveloper.ftw.link

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
 * stopped. While the agent waits on the person it steps aside: at once for an
 * Allow question; for a step that is theirs (a code, a password) it first
 * waits a moment by the notification as a hand. It comes back when the agent
 * acts again. When the person touches the screen it fades back, out of their
 * way ([watcher]). Two agents get two colours that tell apart, and the one
 * not acting stays a while, dimmed, where it last acted. It is left out of
 * the agent's screen reads (overlays never count, [AgentTree.pickWindows])
 * and hidden for the moment a screenshot is taken ([outOfShot]).
 *
 * With Remove animations on (Settings > Accessibility), it jumps instead of
 * flying and its effects hold still; under an animator duration scale
 * below 1 it goes quicker, never slower, so the agent never waits longer.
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
    /** Which agent acts now ("fingerprint/agent"), and each agent's colour, kept apart from the others' ([AgentPointerRules.distinct]). */
    private var actorKey: String? = null
    private val colors = LinkedHashMap<String, Int>()
    /** Until when a touch outside is the agent's own gesture, not the person's (uptime ms). */
    @Volatile private var agentTouchUntil = 0L

    // Main thread only, except [host], read to see the service changed.
    private var view: AgentPointerView? = null
    @Volatile private var host: PhoneControlService? = null
    /** Where the pointer was when it last stepped aside, in screen pixels, so it comes back there. */
    private var lastAt: Pair<Float, Float>? = null
    private var shotHides = 0
    /** Waits under way ([waiting]), so a pointer that comes back mid-wait shows its halo. */
    private var waits = 0
    /** The window that hears the person's touches ([watcher]). */
    private var watcherView: View? = null
    /** The hand by the notification steps aside once it has stayed its while. */
    private val handDone = Runnable { if (stepShown && !live) hide(forget = false) }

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

    /**
     * [agent] on [fingerprint]'s computer acts now: the pointer takes its
     * colour, and a step handed to the person is behind it. A colour another
     * agent already has is turned until the two tell apart; the agent that
     * acted before stays a while, dimmed, where it was.
     */
    fun actor(fingerprint: String, agent: String) {
        if (!agentsOn) return
        val key = "$fingerprint/$agent"
        val base = AgentPointerRules.color(AgentActivity.markOf(fingerprint, agent))
        val wasStep = stepShown
        stepShown = false
        val (next, before) = synchronized(colors) {
            val mine = colors[key] ?: AgentPointerRules.distinct(base, colors.filterKeys { it != key }.values).also {
                colors[key] = it
                while (colors.size > MAX_COLORS) colors.remove(colors.keys.first())
            }
            val was = actorKey?.takeIf { it != key }?.let { colors[it] }
            actorKey = key
            mine to was
        }
        val motion = motion()
        main.post {
            val pointer = view
            if (before != null && before != next) pointer?.ghost(before)
            pointer?.unghost(next)
            pointer?.setMotion(motion.first, motion.second)
        }
        if (next != color) {
            color = next
            main.post { view?.setColor(next) }
        }
        // Back from the person's step, or the service came (or came back) after the agent started.
        if (wasStep || !live || host !== PhoneControlService.running) main.post(syncNow)
    }

    /**
     * Whether [agent] on [fingerprint]'s computer is the one the pointer shows
     * now, with no step of the person's up: only then does its cue ([done],
     * [carry]) show, so a cue never ends the person's turn or lands on
     * another agent's pointer.
     */
    fun showsFor(fingerprint: String, agent: String): Boolean =
        !stepShown && synchronized(colors) { actorKey } == "$fingerprint/$agent"

    /** Remove animations, and the animator duration scale, as the person set them. */
    private fun motion(): Pair<Boolean, Float> {
        val context = appContext ?: return false to 1f
        val scale = runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)
        return (scale <= 0f) to scale
    }

    // ---- steps -----------------------------------------------------------------
    //
    // The pointer leads: an action's step returns once the pointer is where the
    // action happens, and the caller acts then, so the press, drag or typing
    // plays with the real thing instead of after it. Each wait is capped, and
    // nothing waits while the pointer isn't up.

    /**
     * A tap (or long press) on [node]'s middle, with a reticle closing on its
     * bounds: returns as the pointer lands there, for the tap to happen with
     * its press. A tap on Paste drops carried text in.
     */
    suspend fun tap(node: AccessibilityNodeInfo?, long: Boolean = false) {
        if (!showing) return
        val box = bounds(node) ?: return
        lead(AgentPointerView.Step.Tap(box.centerX(), box.centerY(), long, box, paste = !long && isPaste(node)))
    }

    /**
     * Typing [text] into [node]: returns as the pointer parks at the field's
     * start, for the text to go in with its key pulses and a blinking caret.
     */
    suspend fun type(node: AccessibilityNodeInfo?, text: String? = null) {
        if (!showing) return
        val box = bounds(node) ?: return
        lead(AgentPointerView.Step.Type(box.centerX(), box.centerY(), AgentPointerRules.KEY_PULSES, box, text))
    }

    /**
     * A slider set directly to [want]: the pointer goes to its thumb, grips
     * it, slides it to where [want] puts it and lets go. Returns as it grips,
     * for the value to be set then. Over its middle when the slider's range
     * isn't known.
     */
    suspend fun grab(node: AccessibilityNodeInfo?, want: Double) {
        if (!showing) return
        val box = bounds(node) ?: return
        val range = runCatching { node?.rangeInfo }.getOrNull()
        val span = range?.let { it.max - it.min } ?: 0f
        if (range == null || !span.isFinite() || span <= 0f) {
            lead(AgentPointerView.Step.Move(box.centerX(), box.centerY()))
            return
        }
        val from = ((range.current - range.min) / span).coerceIn(0f, 1f)
        val to = ((want.toFloat() - range.min) / span).coerceIn(0f, 1f)
        // Thumbs sit inside the ends; a tall slider runs bottom to top.
        val line = if (box.height() > box.width()) {
            val inset = (box.width() / 2f).coerceAtMost(box.height() / 4f)
            fun y(f: Float) = box.bottom - inset - (box.height() - 2f * inset) * f
            floatArrayOf(box.centerX(), y(from), box.centerX(), y(to))
        } else {
            val inset = (box.height() / 2f).coerceAtMost(box.width() / 4f)
            fun x(f: Float) = box.left + inset + (box.width() - 2f * inset) * f
            floatArrayOf(x(from), box.centerY(), x(to), box.centerY())
        }
        lead(AgentPointerView.Step.Drag(line, GRAB_MS, SLIDE_MS, real = false))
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
    suspend fun gesture(plan: LinkControl.Plan, scroll: String? = null) {
        if (!showing) return
        when (plan) {
            is LinkControl.Plan.Press -> lead(AgentPointerView.Step.Tap(plan.at.x, plan.at.y, plan.ms >= LONG_MS, holdMs = plan.ms))
            is LinkControl.Plan.Drag -> {
                if (plan.path.isEmpty()) return
                lead(AgentPointerView.Step.Drag(flat(plan.path), plan.holdMs, plan.moveMs, scroll = scroll))
            }
            is LinkControl.Plan.Pinch -> {
                if (plan.a.isEmpty() || plan.b.isEmpty()) return
                lead(AgentPointerView.Step.Pinch(flat(plan.a), flat(plan.b), plan.ms))
            }
        }
    }

    /** [points] as x, y pairs, two points at least. */
    private fun flat(points: List<LinkControl.Px>): FloatArray {
        val all = if (points.size == 1) points + points else points
        val out = FloatArray(all.size * 2)
        all.forEachIndexed { i, p ->
            out[2 * i] = p.x
            out[2 * i + 1] = p.y
        }
        return out
    }

    /**
     * The agent's own gesture [plan] is about to play: touches the person's
     * fade ([watcher]) would hear meanwhile are the agent's, not theirs.
     */
    fun touching(plan: LinkControl.Plan) {
        agentTouchUntil = SystemClock.uptimeMillis() + AgentPointerRules.leadCapMs() + LinkControl.waitMs(plan) + AgentPointerRules.OWN_TOUCH_MS
    }

    /**
     * A scroll done by the list itself, shown as the swipe that would have
     * done it: x1, y1, x2, y2 ([AgentTree.scrollSwipe]), with the pointer
     * already at its start ([over]); [direction] puts an arrow at the edge
     * it goes toward.
     */
    fun swipe(line: IntArray, ms: Long, direction: String? = null) {
        if (line.size < 4) return
        play(AgentPointerView.Step.Drag(floatArrayOf(line[0].toFloat(), line[1].toFloat(), line[2].toFloat(), line[3].toFloat()), 0L, ms, scroll = direction))
    }

    /**
     * A `nav` (back, home, recents, notifications, quick settings), shown as
     * the system gesture it stands for. Returns when the action should fire:
     * as back, home or recents let go, or as the shade starts down.
     */
    suspend fun nav(nav: String) {
        lead(AgentPointerView.Step.Nav(nav), AgentPointerRules.leadCapMs(AgentPointerRules.navLeadMs(nav)))
    }

    /** The agent reads the screen: a scan line sweeps down it, and the pointer stays. Never waited on. */
    fun reading() {
        if (!showing) return
        main.post { if (live) view?.scan() }
    }

    /**
     * An app or an app's action opens directly, with nothing tapped: a
     * dotted arc flies from the pointer to where it opens, and with
     * [window] a window grows from there. Never waited on.
     */
    fun shortcut(window: Boolean = true) {
        if (!showing) return
        main.post { if (live) view?.shortcut(window) }
    }

    /** The computer checked a result and it holds (a timer running, a search showing): a check pops. Never waited on. */
    fun done() {
        if (!showing) return
        main.post { if (live) view?.pop() }
    }

    /** [text] was copied (or put on the clipboard): it rides the pointer until it is put somewhere. Never waited on. */
    fun carry(text: String) {
        if (!showing || text.isBlank()) return
        main.post { if (live) view?.carry(text) }
    }

    /** What is selected in [field], as copy or cut takes it, to ride the pointer ([carry]). */
    fun carryFrom(field: AccessibilityNodeInfo?) {
        if (!showing || field == null) return
        val text = runCatching {
            val all = field.text?.toString() ?: return
            val from = field.textSelectionStart
            val to = field.textSelectionEnd
            if (from < 0 || to <= from || to > all.length) return
            all.substring(from, to)
        }.getOrNull() ?: return
        carry(text)
    }

    /** An action failed: the pointer shakes where it is. Never waited on. */
    fun shake() {
        if (!showing) return
        main.post { if (live) view?.shake() }
    }

    /** Runs [block] (a wait, or a screen loading) with a slow breathing halo round the pointer, once it has lasted a moment. */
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

    // ---- a pointer test --------------------------------------------------------
    //
    // Only when the person asks to see the pointer's motions (agent.pointer_test):
    // each motion plays as animation alone, about the screen's middle. Nothing is
    // tapped, swiped, typed, copied or opened, and nothing waits on the person.

    /** Show pointer is on (Settings > Labs). */
    fun switchedOn(context: Context): Boolean {
        appContext = context.applicationContext
        switchOn = enabled(context)
        return switchOn
    }

    /** Remove animations is on, so motions jump and effects hold still ([motion]). */
    val calm: Boolean get() = motion().first

    /** Waits, at most [ms], for the pointer to be up after [actor] brought it; whether it is. */
    suspend fun up(ms: Long = UP_MS): Boolean {
        if (!showing) return false
        return withTimeoutOrNull(ms) {
            while (!(live && withContext(Dispatchers.Main) { view?.isAttachedToWindow == true })) delay(UP_POLL_MS)
            true
        } == true
    }

    /**
     * Plays [motion] ([AgentPointerTestRules.MOTIONS]) on a [w] by [h] screen as
     * animation alone, and returns once it has played: null, or why it didn't.
     */
    suspend fun demo(motion: String, w: Int, h: Int, density: Float): String? {
        if (!showing || !live) return NOT_UP
        val cx = w / 2f
        val cy = h / 2f
        val u = AgentPointerTestRules.unit(w, h, density)
        // Quicker under a shorter animator scale; with animations off, the same pauses, to see where it goes.
        val pace = motion().second.let { if (it > 0f) it.coerceAtMost(1f) else 1f }
        suspend fun rest(ms: Long) = delay((ms * pace).toLong().coerceAtLeast(DEMO_GAP_MS))
        fun on(block: AgentPointerView.() -> Unit) = main.post { if (live) view?.block() }
        fun box(width: Float, height: Float) = RectF(cx - width / 2f, cy - height / 2f, cx + width / 2f, cy + height / 2f)
        when (motion) {
            "travel" -> {
                for ((x, y) in listOf(cx - 3f * u to cy - 4f * u, cx + 3f * u to cy - u, cx to cy + 3f * u)) lead(AgentPointerView.Step.Move(x, y))
                rest(500L)
            }
            "tap" -> {
                lead(AgentPointerView.Step.Tap(cx, cy, false, box(4f * u, 1.2f * u)))
                rest(600L)
            }
            "long_press" -> {
                lead(AgentPointerView.Step.Tap(cx, cy, true, box(4f * u, 1.2f * u)))
                rest(AgentPointerRules.LONG_PRESS_MS + 500L)
            }
            "swipe" -> {
                lead(AgentPointerView.Step.Drag(floatArrayOf(cx + 2.5f * u, cy, cx - 2.5f * u, cy), DEMO_HOLD_MS, DEMO_SWIPE_MS))
                rest(DEMO_SWIPE_MS + 600L)
            }
            "scroll" -> {
                lead(AgentPointerView.Step.Drag(floatArrayOf(cx, cy + 3f * u, cx, cy - 3f * u), DEMO_HOLD_MS, DEMO_SWIPE_MS, scroll = "down"))
                rest(DEMO_SWIPE_MS + AgentPointerRules.EDGE_ARROW_MS + 200L)
            }
            "zigzag" -> {
                lead(AgentPointerView.Step.Drag(AgentPointerTestRules.zigzag(cx, cy, u), DEMO_HOLD_MS, DEMO_ZIGZAG_MS))
                rest(DEMO_ZIGZAG_MS + 600L)
            }
            "slider" -> {
                lead(AgentPointerView.Step.Drag(floatArrayOf(cx - 2.5f * u, cy, cx + 1.5f * u, cy), GRAB_MS, SLIDE_MS, real = false))
                rest(SLIDE_MS + 700L)
            }
            "type" -> {
                lead(AgentPointerView.Step.Type(cx, cy, AgentPointerRules.KEY_PULSES, box(6f * u, u), "Hello"))
                rest(1_200L)
            }
            "pinch" -> {
                val plan = LinkControl.pinch(cx, cy, true, w, h)
                lead(AgentPointerView.Step.Pinch(flat(plan.a), flat(plan.b), plan.ms))
                rest(plan.ms + 600L)
            }
            "wait" -> {
                on { waiting(true) }
                rest(DEMO_WAIT_MS)
                main.post { if (waits == 0) view?.waiting(false) }
                rest(300L)
            }
            "read" -> {
                on { scan() }
                rest(AgentPointerRules.SCAN_MS + 300L)
            }
            "miss" -> {
                on { shake() }
                rest(AgentPointerRules.SHAKE_MS + 300L)
            }
            "done" -> {
                on { pop() }
                rest(AgentPointerRules.POP_MS + 200L)
            }
            "shortcut" -> {
                on { shortcut(true) }
                rest(AgentPointerRules.SHORTCUT_MS * 2 + 600L)
            }
            "carry" -> {
                lead(AgentPointerView.Step.Move(cx - 2f * u, cy - 2f * u))
                on { carry("Copied words") }
                rest(1_400L)
                // Pasted: the chip drops in where it goes.
                lead(AgentPointerView.Step.Tap(cx + u, cy + 2f * u, false, RectF(cx, cy + 1.5f * u, cx + 2f * u, cy + 2.5f * u), paste = true))
                rest(AgentPointerRules.DROP_MS + 600L)
            }
            "nav" -> {
                lead(AgentPointerView.Step.Nav("back"), AgentPointerRules.leadCapMs(AgentPointerRules.navLeadMs("back")))
                rest(700L)
            }
            "screenshot" -> {
                lead(AgentPointerView.Step.Shot(), AgentPointerRules.SHOT_FRAME_MS + AgentPointerRules.LEAD_SLACK_MS)
                rest(120L)
                on { shown(null) }
                rest(AgentPointerRules.SHOT_BACK_MS + 200L)
            }
            "your_turn" -> {
                on { yourTurn() }
                rest(AgentPointerRules.HAND_STAY_MS)
                on { handBack() }
                rest(500L)
            }
            "yield" -> {
                lead(AgentPointerView.Step.Move(cx, cy))
                on { yieldTo() }
                rest(1_500L)
                // Acting again brings it back.
                lead(AgentPointerView.Step.Move(cx + u, cy))
                rest(400L)
            }
            "park" -> {
                on { restNow() }
                rest(1_600L)
                lead(AgentPointerView.Step.Move(cx, cy))
                rest(400L)
            }
            "colors" -> {
                val other = AgentPointerRules.distinct(color, listOf(color))
                lead(AgentPointerView.Step.Move(cx - 1.5f * u, cy))
                // A second agent's pointer stays dimmed where it acted, as this one moves on.
                on { ghost(other) }
                lead(AgentPointerView.Step.Move(cx + 1.5f * u, cy))
                rest(1_800L)
                on { unghost(other) }
                rest(300L)
            }
            else -> return UNKNOWN
        }
        return if (live) null else NOT_UP
    }

    /** After a test, the pointer goes to its corner in a while, as after any work. */
    fun demoDone() {
        main.post { if (live) view?.rest() }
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
     * The pointer draws [marks] one after another ([AgentMark]), sharing the
     * pen's time when there are many ([AgentPointerRules.penMs]), and they stay,
     * until [clearMarks] or until it steps aside. Returns once they are all
     * drawn, or why they aren't.
     */
    suspend fun draw(marks: List<AgentMark>): Drawn {
        if (!showing) return Drawn.NOT_UP
        if (marks.isEmpty()) return Drawn.DONE
        // Many marks share the pen's time, so a big drawing comes out about as quickly as a small one.
        val pens = AgentPointerRules.penMs(marks.map { it.drawMs })
        val steps = marks.mapIndexed { k, mark -> AgentPointerView.Step.Draw(mark, pens[k]) }
        val done = CompletableDeferred<Boolean>()
        steps.last().ready = done
        main.post {
            val pointer = view
            if (live && pointer != null) steps.forEach { pointer.play(it) } else done.complete(false)
        }
        val drawn = withTimeoutOrNull(AgentPointerRules.drawCapMs(pens)) { done.await() }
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

    private fun middle(node: AccessibilityNodeInfo?): Pair<Float, Float>? = bounds(node)?.let { it.centerX() to it.centerY() }

    /** [node]'s bounds on the screen; null with none. */
    private fun bounds(node: AccessibilityNodeInfo?): RectF? {
        node ?: return null
        val r = Rect()
        runCatching { node.getBoundsInScreen(r) }.getOrNull() ?: return null
        if (r.isEmpty) return null
        return RectF(r)
    }

    /** Whether [node] is a Paste button or menu item. */
    private fun isPaste(node: AccessibilityNodeInfo?): Boolean {
        node ?: return false
        val words = runCatching { listOfNotNull(node.text, node.contentDescription).map { it.toString().trim() } }.getOrDefault(emptyList())
        return words.any { it.equals("paste", ignoreCase = true) }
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
        if (want) {
            show(service!!)
            return
        }
        // The person's turn (a code, a password): the pointer waits by the notification as a hand a moment, then steps aside.
        val pointer = view
        val yourTurn = context != null && agentsOn && enabled(context) && asks.get() == 0 && stepShown
        if (yourTurn && live && pointer != null && host === service) {
            live = false
            pointer.yourTurn()
            main.removeCallbacks(handDone)
            main.postDelayed(handDone, AgentPointerRules.HAND_STAY_MS)
            return
        }
        main.removeCallbacks(handDone)
        hide(forget = !agentsOn || context == null || !enabled(context))
    }

    private fun show(service: PhoneControlService) {
        main.removeCallbacks(handDone)
        val current = view
        val (calm, scale) = motion()
        if (current != null && host === service) {
            current.animate().cancel()
            current.animate().alpha(1f).setDuration(AgentPointerRules.FADE_MS).start()
            current.handBack()
            current.setMotion(calm, scale)
            live = true
            return
        }
        if (current != null) {
            current.clear()
            remove(current)
        }
        val pointer = AgentPointerView(service).apply {
            alpha = 0f
            setMotion(calm, scale)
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
        watch(service)
    }

    /**
     * A one-pixel window off the screen's corner that hears every touch
     * outside it (Android tells such a window only that one happened, not
     * where): a touch that isn't the agent's own gesture is the person's, and
     * the pointer fades back out of their way until the agent acts again.
     * Best effort: without it, the pointer just stays.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun watch(service: PhoneControlService) {
        if (watcherView != null) return
        val watcher = View(service).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && SystemClock.uptimeMillis() > agentTouchUntil) view?.yieldTo()
                false
            }
        }
        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Off the screen's corner, so no touch ever lands on it.
            x = -WATCHER_OFF
            y = -WATCHER_OFF
            title = "CalmOS agent pointer touches"
        }
        if (runCatching { service.getSystemService(WindowManager::class.java).addView(watcher, params) }.isSuccess) watcherView = watcher
    }

    private fun unwatch(service: Context) {
        val watcher = watcherView ?: return
        watcherView = null
        runCatching { service.getSystemService(WindowManager::class.java).removeView(watcher) }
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
            unwatch(service ?: current.context)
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
    /** A pointer test's answers for a motion that didn't play. */
    const val NOT_UP = "the pointer stepped aside for the person"
    const val UNKNOWN = "not a pointer motion"
    /** How long a pointer test waits for the pointer to come up, and how often it looks. */
    private const val UP_MS = 1_500L
    private const val UP_POLL_MS = 50L
    /** A pointer test's pause after each motion, at least, so they don't run together. */
    private const val DEMO_GAP_MS = 150L
    private const val DEMO_HOLD_MS = 40L
    private const val DEMO_SWIPE_MS = 320L
    private const val DEMO_ZIGZAG_MS = 1_100L
    private const val DEMO_WAIT_MS = 2_000L
    /** A press this long or longer shows as a long press. */
    private const val LONG_MS = 400L
    private const val SHOT_HIDE_MS = 80L
    /** A slider's grip, and its slide to the new value. */
    private const val GRAB_MS = 90L
    private const val SLIDE_MS = 260L
    /** Agents whose colours are kept apart, at most. */
    private const val MAX_COLORS = 8
    /** How far off the screen's corner the touch window sits, in px. */
    private const val WATCHER_OFF = 16
}

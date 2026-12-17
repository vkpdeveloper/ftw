package com.vkpdeveloper.ftw.link

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot
import kotlin.math.min

/**
 * `control`: the computer drives the phone through its screen mirror. Taps,
 * swipes, long presses, scrolling, typing and the back/home/recents keys,
 * replayed on the phone by [PhoneControlService], Android's accessibility
 * API for gestures.
 *
 * Only what the person does on the computer is replayed; the phone never acts
 * on its own. Five things gate it: the Control from computers switch (off
 * until the person turns it on, behind its own disclosure and consent), the
 * separate accessibility service Android lists for it, that computer's
 * Control the phone switch, a screen share the person allowed on the phone
 * for this session, and that share belonging to the computer that asks.
 * While the first three hold, every share a computer starts comes with
 * control; otherwise it is view only. While a computer can control the
 * phone, the share's notification names it and has Stop control and Stop
 * sharing; nothing is drawn over the phone's screen. Without a notification
 * that can show, a share is view only.
 */
object LinkControl {
    const val FEATURE = "control"

    /** Listed with [FEATURE]: the computer can take control back with [RESUME] after it stopped control itself. */
    const val RESUME_FEATURE = "controlResume"
    const val RESUME = "control.resume"

    /** Its row in Settings > Computers > (a computer). */
    const val ACCESS = "control"

    val REQUESTS = setOf("control.gesture", "control.text", "control.key", "control.nav", "control.stop", RESUME, LinkTyping.REQUEST)

    private const val NOT_SHARING = "Show the phone's screen on this computer first"
    private const val OFF = "Control from computers is off on the phone"
    private const val LOCKED = "Unlock the phone to control it"
    private const val HIDDEN = "The app you shared is not on the phone's screen"
    private const val STOPPED_HERE = "Control was stopped on the phone. Share the screen again to control it."
    private const val VIEW_ONLY = "The phone shares its screen view only right now"

    /** The mirror session a computer may control, or null. */
    @Volatile private var active: ScreenMirror.Session? = null
    /**
     * The share whose computer stopped control itself (`control.stop`), so it may
     * take control back ([RESUME]). Never set when the person stopped control on
     * the phone: that stop holds until the next share.
     */
    @Volatile private var stoppedByComputer: ScreenMirror.Session? = null
    @Volatile private var appContext: Context? = null
    private val main = Handler(Looper.getMainLooper())

    /** The switch is on, its disclosure was accepted, and Android runs the service. */
    fun available(context: Context): Boolean = switchedOn(context) && PhoneControlService.running != null

    /**
     * [available], and Settings > Computers > (that computer) lets [connection] control the phone.
     * A share that computer starts then comes with control; there is no ask per share.
     */
    fun availableFor(context: Context, connection: LinkConnection): Boolean =
        sharesWithControl(available(context), LinkPermissions.allows(context, connection.fingerprint, REQUESTS.first()))

    /** A share comes with control when control is on for the phone and for that computer; otherwise it is view only. */
    fun sharesWithControl(phone: Boolean, computer: Boolean): Boolean = phone && computer

    fun switchedOn(context: Context): Boolean {
        val prefs = Prefs(context)
        return prefs.companionControl && prefs.companionControlConsent
    }

    /**
     * Turns control off: forgets the switch and ends any control session and agents. The
     * accessibility service stays on, since lock and app limits use it too; with the switch off
     * it plays nothing a computer sends.
     */
    fun turnOff(context: Context) {
        Prefs(context).companionControl = false
        revoke()
        LinkAgent.endAll()
        Link.featuresChanged()
    }

    /**
     * A screen share started; [ScreenMirrorService] asks this before it replies, so the reply can say.
     * [control] is what [availableFor] said when the phone asked for consent; it is checked again here.
     */
    internal fun onMirrorStarted(context: Context, session: ScreenMirror.Session, control: Boolean): Boolean {
        if (!control || !availableFor(context, session.connection)) return false
        // The notification is how the person sees and stops control: no notification, no control.
        if (!ScreenMirror.canNotify(context)) {
            android.util.Log.i("LinkControl", "Notifications are off; the share is view only")
            return false
        }
        appContext = context.applicationContext
        lastInput = SystemClock.uptimeMillis()
        active = session
        // The screen stays on while a computer controls the phone ([ScreenHold]); the computer can turn this off.
        awake = true
        main.removeCallbacks(idleTick)
        main.postDelayed(idleTick, ScreenHold.CONTROL_IDLE_MS)
        syncAwake()
        return true
    }

    internal fun onMirrorStopped(session: ScreenMirror.Session) {
        if (stoppedByComputer === session) stoppedByComputer = null
        // A share held after a drop comes back sending: not paused.
        if (pausedShare === session) pausedShare = null
        if (endControl(only = session) == null) return
        awake = false
        syncAwake()
    }

    /** Whether [session] is the share a computer controls now. */
    internal fun controlling(session: ScreenMirror.Session): Boolean = active === session

    /** Keep the phone's screen on while a computer controls it: on from the start of control, off when it ends. */
    @Volatile private var awake = false

    /** The share whose computer's window is out of sight (`screen.set` with `paused`): its screen is let go meanwhile. */
    @Volatile private var pausedShare: ScreenMirror.Session? = null

    /** When the computer in control last sent input, or control began (uptime). */
    @Volatile private var lastInput = 0L

    /** Lets the screen go once the computer in control sent nothing for [ScreenHold.CONTROL_IDLE_MS]; runs while it controls. */
    private val idleTick = object : Runnable {
        override fun run() {
            if (active == null) return
            val left = ScreenHold.CONTROL_IDLE_MS - (SystemClock.uptimeMillis() - lastInput)
            if (left <= 0) syncAwake()
            main.postDelayed(this, if (left > 0) left else ScreenHold.CONTROL_IDLE_MS)
        }
    }

    /**
     * Input from [connection] (a gesture, touch, key, text or pinch, or turning the
     * screen on): while it controls the phone, the screen is held again if it was let go idle.
     */
    internal fun heard(connection: LinkConnection) {
        if (active?.connection !== connection) return
        val now = SystemClock.uptimeMillis()
        val wasIdle = now - lastInput >= ScreenHold.CONTROL_IDLE_MS
        lastInput = now
        if (wasIdle) syncAwake()
    }

    /**
     * `screen.set` with `paused`: [session]'s window went out of sight ([on]) or shows again.
     * While out of sight nobody sees the phone from there, so the screen is let go; showing
     * again counts as input, so the screen is held again.
     */
    internal fun onPaused(session: ScreenMirror.Session, on: Boolean) {
        if (on) {
            pausedShare = session
        } else {
            if (pausedShare === session) pausedShare = null
            if (active === session) lastInput = SystemClock.uptimeMillis()
        }
        syncAwake()
    }

    /**
     * `screen.set` with `awake`: keeps the screen on while [session] controls the
     * phone, through an invisible window of [PhoneControlService] that is there
     * exactly then. True when the screen is kept on now.
     */
    internal fun keepAwake(session: ScreenMirror.Session, on: Boolean): Boolean {
        if (active !== session) return false
        awake = on
        syncAwake()
        return on
    }

    /**
     * Whether the screen should be held on now ([ScreenHold]): for a computer in control that wants it,
     * whose window shows and that sent input lately, or while AI agents use the phone.
     */
    internal fun wantsAwake(): Boolean {
        val session = active
        val control = ScreenHold.forControl(awake, session != null, session != null && pausedShare === session, SystemClock.uptimeMillis() - lastInput)
        return control || LinkAgent.wantsAwake()
    }

    /** Adds or removes the keep-awake window to match [wantsAwake], as it is when the main thread gets to it. */
    internal fun syncAwake() {
        main.post { PhoneControlService.running?.keepAwake(wantsAwake()) }
    }

    /** Stops control for the share running now; the computer keeps seeing the screen. */
    fun revoke() {
        stoppedByComputer = null
        val session = endControl() ?: return
        awake = false
        syncAwake()
        if (session.connection.closed) return
        session.connection.send(JSONObject().put("t", "control.state").put("on", false))
        // The share goes on, view only; its notification says so again.
        val context = appContext ?: return
        if (ScreenMirror.running === session) ScreenMirror.showShare(context, session)
    }

    /**
     * Ends control of the session running now ([only] that one, when given)
     * and lets go of any finger held for it, both under the touch lock, so a
     * press checked against the old session can't put a finger down after.
     * The session it ended, or null when there was none to end.
     */
    private fun endControl(only: ScreenMirror.Session? = null): ScreenMirror.Session? {
        val ended = synchronized(touchLock) {
            val session = active ?: return null
            if (only != null && session !== only) return null
            active = null
            liftHeldLocked()
            session
        }
        // A pinch still held lets go too; outside the touch lock, and no new one can start with control ended.
        LinkPinch.lift()
        return ended
    }

    /**
     * [RESUME]: control comes back to the share [connection] runs, only after that
     * computer stopped control itself, and only as a new share's would: the
     * switches still on and the share's notification able to show, which names
     * the computer again with Stop control. Nothing is asked of the person, as
     * for any share that comes with control.
     */
    private fun resume(context: Context, connection: LinkConnection): JSONObject {
        val share = ScreenMirror.running
        if (share == null || share.held || share.connection !== connection) throw LinkError.denied(NOT_SHARING)
        if (active === share) return JSONObject().put("control", true)
        if (stoppedByComputer !== share) throw LinkError.denied(STOPPED_HERE)
        if (!onMirrorStarted(context, share, control = true)) throw LinkError.denied(VIEW_ONLY)
        stoppedByComputer = null
        ScreenMirror.showShare(context, share)
        return JSONObject().put("control", true)
    }

    /** The service went away in Android: nothing can be controlled. */
    internal fun onServiceGone() {
        revoke()
        LinkAgent.endAll()
        Link.featuresChanged()
    }

    /**
     * One `control.*` request, already known to be in [REQUESTS]. A gesture
     * with `wait` answers once the phone has played it, so the computer never
     * sends one that cuts off the one before.
     */
    suspend fun handle(context: Context, connection: LinkConnection, type: String, m: JSONObject): JSONObject {
        val session = active
        // The computer's own stop, like Stop control in the phone's notification: always allowed, for its own share only.
        if (type == "control.stop") {
            if (session != null && session.connection === connection) {
                revoke()
                stoppedByComputer = session
            }
            return JSONObject()
        }
        if (type == RESUME) return resume(context, connection)
        heard(connection)
        if (!switchedOn(context)) throw LinkError.denied(OFF)
        val service = PhoneControlService.running ?: throw LinkError.denied(OFF)
        if (session == null || session.connection !== connection) throw LinkError.denied(NOT_SHARING)
        // The lock screen is the phone's own: its quick settings, emergency call and PIN pad stay with the person there.
        if (locked(context)) throw LinkError.failed(LOCKED)
        // A share of one app (Android 14+) covers that app only, not what is behind it.
        if (!session.contentVisible) throw LinkError.failed(HIDDEN)
        val ok = JSONObject()
        when (type) {
            "control.gesture" -> {
                val points = parsePath(m.optJSONArray("path"))
                val (screenW, screenH) = service.screenSize()
                val plan = plan(points, session.width, session.height, screenW, screenH)
                    ?: throw LinkError.failed("That was outside the phone's screen")
                // A replayed gesture takes the place of a finger still held from control.touch:
                // Android cuts that finger off as the gesture starts. Only once the gesture is known
                // good, so one that is refused never leaves a finger down that nothing will lift.
                val replaced = synchronized(touchLock) { held.also { held = null } }
                // It takes the place of a pinch still held too.
                LinkPinch.drop()
                val played = CompletableDeferred<Unit>()
                val wait = m.optBoolean("wait")
                val taken = if (wait) service.perform(plan) { played.complete(Unit) } else service.perform(plan)
                if (!taken) {
                    // Android kept the held finger down: let go of it here.
                    if (replaced != null) synchronized(touchLock) { runCatching { replaced.touch.move(emptyList(), lift = true) } }
                    throw LinkError.failed("The phone did not take the gesture")
                }
                if (wait) withTimeoutOrNull(waitMs(plan)) { played.await() }
            }
            "control.text" -> {
                val text = m.optString("text").take(MAX_TEXT)
                if (text.isNotEmpty() && !service.type(text)) throw typingError()
            }
            "control.key" -> {
                val key = m.optString("key")
                if (key !in KEYS) throw LinkError.unsupported("This phone does not know the key $key")
                if (!service.key(key)) throw typingError()
            }
            LinkTyping.REQUEST -> {
                val ops = LinkTyping.parse(m.optJSONArray("ops"))
                if (ops.isNotEmpty() && !service.input(ops)) throw typingError()
            }
            "control.nav" -> {
                val action = m.optString("action")
                if (action !in NAV) throw LinkError.unsupported("This phone does not know $action")
                if (!service.nav(action)) throw LinkError.unsupported("This phone can't do that")
            }
        }
        return ok
    }

    private fun locked(context: Context): Boolean =
        context.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked ?: true

    private fun typingError(): LinkError =
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
            LinkError.unsupported("Typing from the computer needs Android 13 or newer. Tap the phone's keyboard on screen instead.")
        } else {
            LinkError.failed("Tap a text field on the phone first")
        }

    const val MAX_TEXT = 4_000

    /** `control.key` names. */
    val KEYS = setOf(
        "backspace", "delete", "enter", "tab", "left", "right", "up", "down", "home", "end",
        "select_all", "copy", "cut",
    )

    /** `control.nav` names. No power menu: it holds power off and emergency SOS, which stay with the person on the phone. */
    val NAV = setOf("back", "home", "recents", "notifications", "quick_settings", "lock", "volume_up", "volume_down")

    // ---- live touch ------------------------------------------------------

    /** `control.touch` phases. */
    const val DOWN = "down"
    const val MOVE = "move"
    const val UP = "up"
    const val CANCEL = "cancel"

    /** A finger held with no part of its touch for this long is lifted: the computer went away mid-touch. */
    const val TOUCH_IDLE_MS = 3_000L
    /** A held touch's times run this long; a finger is seldom held longer. */
    private const val TOUCH_MAX_MS = 3_600_000L

    /** Whether this phone can hold a finger down between the parts of a touch (`touch` in the screen.start reply). */
    fun canHoldFinger(): Boolean = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O

    private class Held(
        val connection: LinkConnection,
        val session: ScreenMirror.Session,
        val touch: LiveTouch,
        val screenW: Int,
        val screenH: Int,
        @Volatile var heard: Long,
    )

    private val touchLock = Any()
    private var held: Held? = null
    private val idleCheck = object : Runnable {
        override fun run() {
            synchronized(touchLock) {
                val finger = held ?: return
                if (SystemClock.uptimeMillis() - finger.heard < TOUCH_IDLE_MS) {
                    main.postDelayed(this, TOUCH_IDLE_MS / 3)
                    return
                }
                runCatching { finger.touch.move(emptyList(), lift = true) }
                held = null
            }
        }
    }

    /**
     * `control.touch`: one part of a touch the computer sends as it happens.
     * Runs on the connection's reader thread, so the parts play in the order
     * they came. The press ([DOWN]) carries an [id] and is answered, refused
     * as control.gesture would be; the moves and the release are events, and
     * one that no finger is down for is dropped. A press asked with `time` is
     * answered with when the finger went down on the screen stream's clock
     * ([StreamClock]), for the computer's delay readout.
     */
    fun touch(context: Context, connection: LinkConnection, m: JSONObject, id: Int?) {
        heard(connection)
        try {
            val downAt = touchPart(context, connection, m)
            if (id != null) connection.reply(id, StreamClock.touchReply(downAt, m.optBoolean("time")))
        } catch (e: LinkError) {
            if (id != null) connection.replyError(id, e)
        } catch (e: Exception) {
            Log.w("LinkControl", "control.touch failed", e)
            if (id != null) connection.replyError(id, LinkError.failed("The phone did not take the touch"))
        }
    }

    /** Plays one part; for a press, returns when its finger went down on the stream's clock, if the phone knows. */
    private fun touchPart(context: Context, connection: LinkConnection, m: JSONObject): Long? {
        val phase = m.optString("phase")
        if (phase == DOWN) {
            val points = parsePoints(m.optJSONArray("path"), TOUCH_MAX_MS).ifEmpty { throw LinkError.failed("No gesture") }
            return touchDown(context, connection, points)
        }
        if (phase != MOVE && phase != UP && phase != CANCEL) throw LinkError.unsupported("This phone does not know $phase")
        val points = parsePoints(m.optJSONArray("path"), TOUCH_MAX_MS)
        // A move goes nowhere on the lock screen, as a press would not; the release still lets go.
        val lockedNow = phase == MOVE && locked(context)
        synchronized(touchLock) {
            val finger = held?.takeIf { it.connection === connection } ?: return null
            val lift = phase != MOVE
            if (active !== finger.session) {
                // Control ended mid-touch; endControl normally let go already.
                liftHeldLocked()
                return null
            }
            if (lockedNow || (phase == MOVE && !finger.session.contentVisible)) {
                // The phone locked, or the shared app left the screen, under a held finger: it lifts where it is.
                liftHeldLocked()
                return null
            }
            finger.heard = SystemClock.uptimeMillis()
            val session = finger.session
            val path = points.map {
                LiveTouch.Timed(toScreen(it.x, it.y, session.width, session.height, finger.screenW, finger.screenH, clamp = true)!!, it.t)
            }
            val ok = finger.touch.move(if (phase == CANCEL) emptyList() else path, lift)
            if (lift || !ok || !finger.touch.isDown) held = null
        }
        return null
    }

    private fun touchDown(context: Context, connection: LinkConnection, points: List<Point>): Long? {
        val session = active
        if (!switchedOn(context)) throw LinkError.denied(OFF)
        val service = PhoneControlService.running ?: throw LinkError.denied(OFF)
        if (session == null || session.connection !== connection) throw LinkError.denied(NOT_SHARING)
        if (locked(context)) throw LinkError.failed(LOCKED)
        if (!session.contentVisible) throw LinkError.failed(HIDDEN)
        val finger = service.finger() ?: throw LinkError.unsupported("Touches as they happen need Android 8 or newer")
        val (screenW, screenH) = service.screenSize()
        val start = points.first()
        val at = toScreen(start.x, start.y, session.width, session.height, screenW, screenH, clamp = false)
            ?: throw LinkError.failed("That was outside the phone's screen")
        return synchronized(touchLock) {
            // Control may have ended since the checks above; a finger put down now would have nothing to lift it.
            if (active !== session) throw LinkError.denied(NOT_SHARING)
            // The touch takes the place of a pinch still held (control.pinch). Only past the check above,
            // so a refused press leaves the pinch for endControl to lift.
            LinkPinch.drop()
            // A touch whose release never came: Android cancels its finger when the new one goes down.
            held = null
            val touch = LiveTouch(finger) { SystemClock.uptimeMillis() }
            if (!touch.down(at)) throw LinkError.failed("The phone did not take the touch")
            val downAt = session.clock.stamp(StreamClock.nowUs())
            held = Held(connection, session, touch, screenW, screenH, SystemClock.uptimeMillis())
            main.removeCallbacks(idleCheck)
            main.postDelayed(idleCheck, TOUCH_IDLE_MS / 3)
            if (points.size > 1) {
                val rest = points.drop(1).map {
                    LiveTouch.Timed(toScreen(it.x, it.y, session.width, session.height, screenW, screenH, clamp = true)!!, it.t)
                }
                touch.move(rest, lift = false)
            }
            downAt
        }
    }

    /** Lets go of a finger still held for a touch: control or the share ended under it. Called with [touchLock] held. */
    private fun liftHeldLocked() {
        val finger = held ?: return
        held = null
        runCatching { finger.touch.move(emptyList(), lift = true) }
    }

    /** Forgets a finger still held from control.touch: a pinch took its place on the phone, which cuts it off by itself. */
    internal fun dropTouch() {
        synchronized(touchLock) { held = null }
    }

    /**
     * The share [connection] controls now and the service that plays its
     * input, for a press that starts something held (a pinch); refused as a
     * touch's press is.
     */
    internal fun controlled(context: Context, connection: LinkConnection): Pair<ScreenMirror.Session, PhoneControlService> {
        val session = active
        if (!switchedOn(context)) throw LinkError.denied(OFF)
        val service = PhoneControlService.running ?: throw LinkError.denied(OFF)
        if (session == null || session.connection !== connection) throw LinkError.denied(NOT_SHARING)
        if (locked(context)) throw LinkError.failed(LOCKED)
        if (!session.contentVisible) throw LinkError.failed(HIDDEN)
        return session to service
    }

    // ---- gestures --------------------------------------------------------

    /** One point of what the person drew on the computer: 0..1 of the mirrored frame, and ms since the press. */
    data class Point(val x: Float, val y: Float, val t: Long)

    /** A point on the phone's screen, in pixels. */
    data class Px(val x: Float, val y: Float)

    sealed class Plan {
        /** Press at [at] for [ms]: a tap, or a long press when long enough. */
        data class Press(val at: Px, val ms: Long) : Plan()

        /** Hold at the first point for [holdMs] (0 for none), then move along [path] over [moveMs]. */
        data class Drag(val path: List<Px>, val holdMs: Long, val moveMs: Long) : Plan()

        /** Two fingers down at once, each moving along its own path ([a], [b]) over [ms]: a pinch. */
        data class Pinch(val a: List<Px>, val b: List<Px>, val ms: Long) : Plan()
    }

    /** A pinch's fingers move this long. */
    const val PINCH_MS = 450L

    /**
     * A pinch around ([cx], [cy]) on a [w]×[h] screen: two fingers on a
     * diagonal, moving apart to zoom in ([zoomIn]) or together to zoom out,
     * kept on the screen.
     */
    fun pinch(cx: Float, cy: Float, zoomIn: Boolean, w: Int, h: Int): Plan.Pinch {
        val side = min(w, h).toFloat()
        val near = side * 0.06f
        val far = side * 0.26f
        val (from, to) = if (zoomIn) near to far else far to near
        // Room for the far reach on every side, so neither finger leaves the screen.
        val x = cx.coerceIn(far + 2f, w - far - 2f)
        val y = cy.coerceIn(far + 2f, h - far - 2f)
        fun finger(sign: Float) = listOf(Px(x + sign * from, y + sign * from), Px(x + sign * to, y + sign * to))
        return Plan.Pinch(finger(-1f), finger(1f), PINCH_MS)
    }

    private const val MAX_POINTS = 400
    private const val MAX_PATH_POINTS = 120
    /** Movement under this share of the frame's diagonal is a press, not a drag. */
    private const val SLOP = 0.012f
    /** A still press this long before moving is a long press then drag (moving icons, selecting text). */
    const val HOLD_MS = 350L
    /** A click shorter than [HOLD_MS] plays as a tap this long, so the phone answers as soon as the button comes up. */
    const val TAP_MS = 40L
    /** Longest a gesture's answer waits for the phone to play it. */
    private const val MAX_WAIT_MS = 12_000L
    private const val MAX_MS = 10_000L

    /** `path` is a flat array: x, y, t, x, y, t… */
    fun parsePath(array: JSONArray?): List<Point> = parsePoints(array).ifEmpty { throw LinkError.failed("No gesture") }

    /** [parsePath], where no points is no points: a part of a touch that only says the finger is still down. */
    fun parsePoints(array: JSONArray?, maxMs: Long = MAX_MS): List<Point> {
        if (array == null) return emptyList()
        val count = min(array.length() / 3, MAX_POINTS)
        return List(count) { i ->
            val x = array.optDouble(i * 3).toFloat()
            val y = array.optDouble(i * 3 + 1).toFloat()
            if (!x.isFinite() || !y.isFinite()) throw LinkError.failed("No gesture")
            Point(x, y, array.optLong(i * 3 + 2).coerceIn(0, maxMs))
        }
    }

    /**
     * Turns what was drawn on the [frameW]×[frameH] mirror into a gesture on
     * the [screenW]×[screenH] screen. Android letterboxes the screen into the
     * mirror when they differ (after the phone turns), so the frame's bars
     * map nowhere. Null when the press began outside the screen.
     */
    fun plan(points: List<Point>, frameW: Int, frameH: Int, screenW: Int, screenH: Int): Plan? {
        if (points.isEmpty() || frameW <= 0 || frameH <= 0 || screenW <= 0 || screenH <= 0) return null
        val start = points.first()
        val first = toScreen(start.x, start.y, frameW, frameH, screenW, screenH, clamp = false) ?: return null
        val end = points.last().t.coerceIn(1, MAX_MS)
        val diagonal = hypot(1f, frameH.toFloat() / frameW)
        val moved = points.indexOfFirst { hypot(it.x - start.x, (it.y - start.y) * frameH / frameW) > SLOP * diagonal }
        if (moved < 0) return Plan.Press(first, pressMs(end))
        val holdMs = points[moved - 1].t.coerceIn(0, MAX_MS).let { if (it >= HOLD_MS) it else 0L }
        val moving = points.subList(if (holdMs > 0) moved - 1 else 0, points.size)
        val path = thin(moving).map { toScreen(it.x, it.y, frameW, frameH, screenW, screenH, clamp = true)!! }
        val moveMs = (end - holdMs).coerceIn(10, MAX_MS)
        return Plan.Drag(listOf(first) + path.drop(1), holdMs, moveMs)
    }

    /** How long a press plays: a click is a quick tap, a long press keeps its length. */
    fun pressMs(ms: Long): Long = if (ms < HOLD_MS) TAP_MS else ms

    /** How long a `wait` answer waits for [plan] to play, with room for the phone to start it. */
    fun waitMs(plan: Plan): Long {
        val playing = when (plan) {
            is Plan.Press -> plan.ms
            is Plan.Drag -> plan.holdMs + plan.moveMs
            is Plan.Pinch -> plan.ms
        }
        return (playing + 1_000L).coerceAtMost(MAX_WAIT_MS)
    }

    private fun thin(points: List<Point>): List<Point> {
        if (points.size <= MAX_PATH_POINTS) return points
        val step = (points.size - 1).toFloat() / (MAX_PATH_POINTS - 1)
        return List(MAX_PATH_POINTS) { points[(it * step).toInt().coerceAtMost(points.size - 1)] }
    }

    /** A 0..1 frame point on the screen; outside the screen is null unless [clamp]. */
    fun toScreen(nx: Float, ny: Float, frameW: Int, frameH: Int, screenW: Int, screenH: Int, clamp: Boolean): Px? {
        val scale = min(frameW.toFloat() / screenW, frameH.toFloat() / screenH)
        val offsetX = (frameW - screenW * scale) / 2f
        val offsetY = (frameH - screenH * scale) / 2f
        val x = (nx * frameW - offsetX) / scale
        val y = (ny * frameH - offsetY) / scale
        val inside = x >= -1f && y >= -1f && x <= screenW + 1f && y <= screenH + 1f
        if (!inside && !clamp) return null
        return Px(x.coerceIn(0f, screenW - 1f), y.coerceIn(0f, screenH - 1f))
    }
}

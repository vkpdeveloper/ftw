package com.vkpdeveloper.ftw.link

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.InputMethod
import android.content.Context
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import com.vkpdeveloper.ftw.link.LinkControl.Plan

/**
 * Control from computers and AI agents, as the base of CalmOS's one
 * accessibility service ([com.vkpdeveloper.ftw.helper.MyAccessibilityService],
 * which adds lock, app limits and deep mode). One switch in Android's
 * Accessibility settings turns all of it on.
 *
 * What it does here stays gated in CalmOS: control and agents only work once
 * the person accepted the disclosure and turned Control from computers on
 * ([LinkControl.switchedOn]); turning the service on for lock or app limits
 * alone never lets a computer in.
 *
 * In the Play build it cannot read the screen (res/xml/accessibility_service_config.xml):
 * it only replays the gestures, keys and text a computer sends through
 * [LinkControl]. The full build's configuration (src/full/res/xml) also lets
 * it read windows and take screenshots, for AI agents a computer was allowed
 * ([LinkAgent]), and confirm CalmOS's own screen-share dialog for the person
 * ([ScreenConsentTap]); it listens to screen changes only while an agent uses
 * the phone or a share waits for that dialog ([refreshEvents]). It draws
 * nothing on the phone: the screen share's notification says which computer
 * controls it and stops it ([ScreenMirror.notification]), and agents have
 * their own ([AgentNotices]).
 */
abstract class PhoneControlService : AccessibilityService() {
    /** The invisible window that holds the screen on, while there is one. */
    private var awakeWindow: View? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        setRunning(this)
        refreshEvents()
        if (com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL) ScreenConsentTap.attach(this)
        Link.featuresChanged()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        releaseAwake()
        DevDisplay.keyboardServiceGone()
        ScreenConsentTap.detach(this)
        DevInspector.serviceGone(this)
        if (running === this) setRunning(null)
        LinkControl.onServiceGone()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        releaseAwake()
        ScreenConsentTap.detach(this)
        DevInspector.serviceGone(this)
        if (running === this) setRunning(null)
        super.onDestroy()
    }

    /** Recent screen changes (uptime, kind, app, view), from the events [refreshEvents] turns on; agents wait for them to settle ([AgentSettle]), and `agent.wait` checks again on each ([AgentWait.screenChanged]). */
    internal val events = AgentSettle.Events()

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL && focusMayHaveMoved(event)) {
            DevDisplay.keyboardMoved(this)
            // Only the keyboard listens for focus events.
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) return
        }
        val kind = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> AgentSettle.STATE
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> AgentSettle.SCROLL
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> AgentSettle.WINDOWS
            else -> AgentSettle.CONTENT
        }
        val key = AgentSettle.key(event.windowId, event.className, event.contentChangeTypes)
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) event.displayId else Display.DEFAULT_DISPLAY
        events.add(SystemClock.uptimeMillis(), kind, event.packageName?.toString(), key, display)
        AgentWait.screenChanged()
        if (com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL) {
            ScreenConsentTap.onEvent(this, event)
            DevAutoConfirm.onEvent(this, event)
            DevWatch.onEvent(this, event)
            DevInspector.onEvent(this, event)
        }
    }

    /** Whether the input focus may have moved to another display, which the phone's keyboard follows ([DevDisplay.keyboardMoved]). */
    private fun focusMayHaveMoved(event: AccessibilityEvent): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && when (event.eventType) {
        AccessibilityEvent.TYPE_VIEW_FOCUSED -> true
        AccessibilityEvent.TYPE_WINDOWS_CHANGED ->
            event.windowChanges and (AccessibilityEvent.WINDOWS_CHANGE_FOCUSED or AccessibilityEvent.WINDOWS_CHANGE_ADDED) != 0
        else -> false
    }

    /**
     * The service's own keyboard (Android 13+), which types for agents: each field it starts on may be one on a
     * test display, whose keyboard Android would show on the phone's screen ([DevDisplay.keyboardMoved]).
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onCreateInputMethod(): InputMethod = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            if (com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL) DevDisplay.keyboardMoved(this@PhoneControlService)
        }
    }

    /**
     * The events this service listens to now: the base, plus screen changes
     * for agents or a pending share. The rest of the time apps send this
     * service only what lock and app limits need ([BASE_EVENTS]). Any thread,
     * one at a time, so an older set can't replace a newer one.
     */
    @Synchronized
    fun refreshEvents() {
        val info = runCatching { serviceInfo }.getOrNull() ?: return
        val full = com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL
        val types = BASE_EVENTS or
            (if (full && LinkAgent.wantsAwake()) SCREEN_EVENTS else 0) or
            (if (full && ScreenMirror.request != null) ScreenConsentTap.EVENTS else 0) or
            (if (full && DevAutoConfirm.armed) DevAutoConfirm.EVENTS else 0) or
            (if (full && DevWatch.active) DevWatch.EVENTS else 0) or
            (if (full && DevDisplay.watchesKeyboard) DevDisplay.KEYBOARD_EVENTS else 0) or
            (if (full && DevInspector.active) DevInspector.EVENTS else 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // While Android caches nodes for this service it sends it every content, scroll, click, focus and text
            // change, whatever eventTypes says, and any node read starts that again. So off is said each time, in
            // case of a late read, and on only when it was off, as saying it empties the cache.
            val watching = types != BASE_EVENTS
            if (!watching || !isCacheEnabled) runCatching { setCacheEnabled(watching) }
        }
        if (info.eventTypes == types) return
        info.eventTypes = types
        runCatching { serviceInfo = info }
    }

    override fun onInterrupt() = Unit

    /** The real size of the screen as it is turned now, in pixels. */
    fun screenSize(): Pair<Int, Int> = realSize(this)

    /** Plays [plan]; [done], if given, runs once it has played or was cut off, on the main thread. */
    fun perform(plan: Plan, done: (() -> Unit)? = null): Boolean {
        // The display an agent request acts on (Dev Mode's test display, or the phone's), read here on the caller's thread.
        val display = DevDisplay.current()
        return when (plan) {
            is Plan.Press -> dispatch(GestureDescription.StrokeDescription(pathOf(listOf(plan.at)), 0, plan.ms), done, display)
            is Plan.Drag -> if (plan.holdMs > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                holdThenMove(plan, done, display)
            } else {
                // Before Android 8 a stroke can't be continued, so the hold is left out.
                dispatch(GestureDescription.StrokeDescription(pathOf(plan.path), 0, plan.moveMs), done, display)
            }
            is Plan.Pinch -> dispatchGesture(
                DevDisplay.aim(GestureDescription.Builder(), display)
                    .addStroke(GestureDescription.StrokeDescription(pathOf(plan.a), 0, plan.ms))
                    .addStroke(GestureDescription.StrokeDescription(pathOf(plan.b), 0, plan.ms))
                    .build(),
                played(done),
                null,
            )
        }
    }

    /** A long press that turns into a move, one stroke continued, so the app sees one finger. */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun holdThenMove(plan: Plan.Drag, done: (() -> Unit)?, display: Int): Boolean {
        val hold = GestureDescription.StrokeDescription(pathOf(listOf(plan.path.first())), 0, plan.holdMs, true)
        return dispatchGesture(
            DevDisplay.aim(GestureDescription.Builder(), display).addStroke(hold).build(),
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    val move = hold.continueStroke(pathOf(plan.path), 0, plan.moveMs, false)
                    if (!dispatchGesture(DevDisplay.aim(GestureDescription.Builder(), display).addStroke(move).build(), played(done), null)) done?.invoke()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    done?.invoke()
                }
            },
            null,
        )
    }

    /** A finger held down between the parts of a touch the computer sends as it happens; null before Android 8. */
    internal fun finger(): LiveTouch.Finger? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) HeldFinger() else null

    /**
     * One stroke continued part by part: each part starts where the last one
     * ended and keeps the finger down after it, until the part that lifts it.
     * Android queues a part sent while the one before still plays, so parts
     * may follow each other as fast as they come.
     */
    @RequiresApi(Build.VERSION_CODES.O)
    private inner class HeldFinger : LiveTouch.Finger {
        private var stroke: GestureDescription.StrokeDescription? = null
        /** Counts fingers put down, so a late cancel of an earlier one leaves this one alone. */
        @Volatile private var generation = 0
        @Volatile private var cut = false
        override val broken: Boolean get() = cut

        override fun down(at: LinkControl.Px): Boolean {
            val next = GestureDescription.StrokeDescription(pathOf(listOf(at)), 0, 1, true)
            generation++
            cut = false
            stroke = next
            return send(next)
        }

        override fun move(path: List<LinkControl.Px>, ms: Long, lift: Boolean): Boolean {
            val held = stroke ?: return false
            val next = try {
                held.continueStroke(pathOf(path), 0, ms.coerceAtLeast(1), !lift)
            } catch (e: RuntimeException) {
                // A part Android won't take (a path it can't use): the finger is as good as cut off.
                cut = true
                return false
            }
            stroke = if (lift) null else next
            return send(next)
        }

        private fun send(next: GestureDescription.StrokeDescription): Boolean {
            val mine = generation
            val watch = object : AccessibilityService.GestureResultCallback() {
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (mine == generation) cut = true
                }
            }
            val ok = runCatching { dispatchGesture(GestureDescription.Builder().addStroke(next).build(), watch, null) }.getOrDefault(false)
            if (!ok) cut = true
            return ok
        }
    }

    /** Two fingers held down between the parts of a pinch the computer sends as it happens; null before Android 8. */
    internal fun twoFingers(): LivePinch.Fingers? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) HeldFingers() else null

    /**
     * Two strokes continued part by part, like [HeldFinger]: each part
     * continues both, from where each finger is, in one gesture, so Android
     * moves them together; the last part lifts both.
     */
    @RequiresApi(Build.VERSION_CODES.O)
    private inner class HeldFingers : LivePinch.Fingers {
        private var strokes: Pair<GestureDescription.StrokeDescription, GestureDescription.StrokeDescription>? = null
        /** Counts pinches put down, so a late cancel of an earlier one leaves this one alone. */
        @Volatile private var generation = 0
        @Volatile private var cut = false
        override val broken: Boolean get() = cut

        override fun down(a: LinkControl.Px, b: LinkControl.Px): Boolean {
            val next = GestureDescription.StrokeDescription(pathOf(listOf(a)), 0, 1, true) to
                GestureDescription.StrokeDescription(pathOf(listOf(b)), 0, 1, true)
            generation++
            cut = false
            strokes = next
            return send(next)
        }

        override fun move(a: List<LinkControl.Px>, b: List<LinkControl.Px>, ms: Long, lift: Boolean): Boolean {
            val held = strokes ?: return false
            val time = ms.coerceAtLeast(1)
            val next = try {
                held.first.continueStroke(pathOf(a), 0, time, !lift) to held.second.continueStroke(pathOf(b), 0, time, !lift)
            } catch (e: RuntimeException) {
                // A part Android won't take: the pinch is as good as cut off.
                cut = true
                return false
            }
            strokes = if (lift) null else next
            return send(next)
        }

        private fun send(next: Pair<GestureDescription.StrokeDescription, GestureDescription.StrokeDescription>): Boolean {
            val mine = generation
            val watch = object : AccessibilityService.GestureResultCallback() {
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (mine == generation) cut = true
                }
            }
            val gesture = runCatching { GestureDescription.Builder().addStroke(next.first).addStroke(next.second).build() }.getOrNull()
            val ok = gesture != null && runCatching { dispatchGesture(gesture, watch, null) }.getOrDefault(false)
            if (!ok) cut = true
            return ok
        }
    }

    private fun dispatch(stroke: GestureDescription.StrokeDescription, done: (() -> Unit)?, display: Int = Display.DEFAULT_DISPLAY): Boolean =
        dispatchGesture(DevDisplay.aim(GestureDescription.Builder(), display).addStroke(stroke).build(), played(done), null)

    private fun played(done: (() -> Unit)?): GestureResultCallback? = done?.let { callback ->
        object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = callback()

            override fun onCancelled(gestureDescription: GestureDescription?) = callback()
        }
    }

    private fun pathOf(points: List<LinkControl.Px>): Path = Path().apply {
        moveTo(points.first().x, points.first().y)
        points.drop(1).forEach { lineTo(it.x, it.y) }
    }

    /** One keyboard for every display: two runs' keys go one at a time, each checked to land on its own display. */
    private val keyboard = Any()

    /** Types into the focused field; Android 13+ only, where the service may act as a keyboard. */
    fun type(text: String): Boolean = synchronized(keyboard) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val input = inputMethod?.currentInputConnection ?: return false
        DevDisplay.checkKeyboard(this)
        input.commitText(text, 1, null)
        return true
    }

    fun key(key: String): Boolean = synchronized(keyboard) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val input = inputMethod?.currentInputConnection ?: return false
        DevDisplay.checkKeyboard(this)
        val menu = when (key) {
            "select_all" -> android.R.id.selectAll
            "copy" -> android.R.id.copy
            "cut" -> android.R.id.cut
            else -> null
        }
        if (menu != null) {
            input.performContextMenuAction(menu)
            return true
        }
        val code = when (key) {
            "backspace" -> KeyEvent.KEYCODE_DEL
            "delete" -> KeyEvent.KEYCODE_FORWARD_DEL
            "enter" -> KeyEvent.KEYCODE_ENTER
            "tab" -> KeyEvent.KEYCODE_TAB
            "left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "up" -> KeyEvent.KEYCODE_DPAD_UP
            "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "home" -> KeyEvent.KEYCODE_MOVE_HOME
            "end" -> KeyEvent.KEYCODE_MOVE_END
            else -> return false
        }
        input.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        input.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return true
    }

    /**
     * Plays a `control.input`'s parts in order into the focused field ([LinkTyping]);
     * Android 13+ only. False when no field takes them, before or partway through.
     */
    fun input(ops: List<LinkTyping.Op>): Boolean = synchronized(keyboard) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        for (op in ops) {
            // Again for each part: an Enter or a Tab may move the focus to another field.
            val input = inputMethod?.currentInputConnection ?: return false
            DevDisplay.checkKeyboard(this)
            when (op) {
                is LinkTyping.Op.Text -> {
                    if (op.replace > 0) input.deleteSurroundingText(op.replace, 0)
                    if (op.text.isNotEmpty()) input.commitText(op.text, 1, null)
                }
                is LinkTyping.Op.Key -> {
                    val strokes = LinkTyping.strokes(op)
                    if (strokes == null) {
                        LinkTyping.menuAction(op.key)?.let { input.performContextMenuAction(it) }
                        continue
                    }
                    for (stroke in strokes) {
                        val now = SystemClock.uptimeMillis()
                        val action = if (stroke.down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
                        // As the phone's own keyboard sends keys: from the virtual keyboard, keeping touch mode.
                        input.sendKeyEvent(
                            KeyEvent(
                                now, now, action, stroke.code, 0, stroke.meta,
                                KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                            ),
                        )
                    }
                }
            }
        }
        return true
    }

    fun nav(action: String): Boolean {
        val global = when (action) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "lock" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else return false
            "volume_up", "volume_down" -> {
                val direction = if (action == "volume_up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                getSystemService(AudioManager::class.java)
                    .adjustSuggestedStreamVolume(direction, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI)
                return true
            }
            else -> return false
        }
        return performGlobalAction(global)
    }

    /**
     * Keeps the screen on while [LinkControl.wantsAwake] says so ([ScreenHold]): a 1x1 window
     * that draws nothing, takes no touches and never takes focus, carrying FLAG_KEEP_SCREEN_ON.
     * Nothing shows on the phone for control itself; its notification says who controls it. Main thread.
     */
    fun keepAwake(on: Boolean) {
        if (!on) return releaseAwake()
        if (awakeWindow != null) return
        val view = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            keepScreenOn = true
        }
        runCatching { getSystemService(WindowManager::class.java).addView(view, awakeParams()) }
            .onSuccess { awakeWindow = view }
            .onFailure { android.util.Log.w(TAG, "Could not keep the screen on", it) }
    }

    private fun releaseAwake() {
        val view = awakeWindow ?: return
        awakeWindow = null
        runCatching { getSystemService(WindowManager::class.java).removeView(view) }
    }

    companion object {
        private const val TAG = "PhoneControl"

        /** What lock, app limits and deep mode always need: which app is in front. */
        const val BASE_EVENTS = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED

        /** What tells an agent the screen is still changing after an action. */
        const val SCREEN_EVENTS = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
            AccessibilityEvent.TYPE_WINDOWS_CHANGED or
            AccessibilityEvent.TYPE_VIEW_SCROLLED

        /** The keep-awake window: one pixel in a corner, see-through, no touches, no focus, screen held on. */
        internal fun awakeParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "CalmOS keep awake"
        }

        @Volatile var running: PhoneControlService? = null
            private set

        private val connectedFlow = kotlinx.coroutines.flow.MutableStateFlow(false)

        /** Android runs the service now; settings pages follow this rather than reading it once. */
        val connected: kotlinx.coroutines.flow.StateFlow<Boolean> = connectedFlow

        private fun setRunning(service: PhoneControlService?) {
            running = service
            connectedFlow.value = service != null
        }

        /** The whole screen as it is turned now, bars included, in pixels; 0×0 when Android has no display. */
        @Suppress("DEPRECATION")
        fun realSize(context: Context): Pair<Int, Int> {
            val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
                ?: return 0 to 0
            val size = Point()
            display.getRealSize(size)
            return size.x to size.y
        }

        /**
         * Whether Android has this service on. Running is the surest sign; some phones' settings
         * don't list it the way stock Android does, so Android's own list of enabled services and
         * the raw setting are each enough too.
         */
        fun enabledInSettings(context: Context): Boolean {
            if (running != null) return true
            val mine = PhoneControlSetup.component(context)
            val manager = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
            val listed = runCatching {
                manager?.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    .orEmpty()
                    .any { it.resolveInfo?.serviceInfo?.let { info -> info.packageName == mine.packageName && info.name == mine.className } == true }
            }.getOrDefault(false)
            if (listed) return true
            val enabled = android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            return enabled.split(':').any { entry ->
                val name = android.content.ComponentName.unflattenFromString(entry.trim()) ?: return@any false
                name.packageName == mine.packageName && name.className == mine.className
            }
        }
    }
}

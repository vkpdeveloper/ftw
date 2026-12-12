package com.vkpdeveloper.ftw.link

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.Build
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView
import androidx.annotation.RequiresApi
import com.vkpdeveloper.ftw.link.LinkControl.Plan

/**
 * The accessibility service behind Control from computers, separate from
 * ftw's own (double-tap to lock and the rest), so Android lists it on its
 * own and turning one off leaves the other.
 *
 * It listens to no accessibility events and cannot read the screen
 * (res/xml/phone_control_service_config.xml): it only replays the gestures,
 * keys and text a computer sends through [LinkControl], and draws the pill
 * that says the phone is being controlled.
 */
class PhoneControlService : AccessibilityService() {
    private var indicator: View? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        val prefs = com.vkpdeveloper.ftw.data.Prefs(this)
        // Without the disclosure accepted in ftw, the service stays off (Google Play's rule):
        // say why, so the switch flipping back in Android's settings isn't a mystery.
        if (!prefs.companionControlConsent) {
            android.util.Log.i(TAG, "Connected without consent; turning off")
            val app = getString(com.vkpdeveloper.ftw.R.string.app_name)
            val note = "Open $app > Settings > Computers > Control from computers and accept first, then turn this on."
            android.widget.Toast.makeText(this, note, android.widget.Toast.LENGTH_LONG).show()
            runCatching { disableSelf() }
            return
        }
        // Turning the service on in Android's settings is the person turning control on, even when
        // ftw's own switch was off (turned off earlier, or the switch and Android's got out of step).
        if (!prefs.companionControl) prefs.companionControl = true
        setRunning(this)
        Link.featuresChanged()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        hideIndicator()
        if (running === this) setRunning(null)
        LinkControl.onServiceGone()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        hideIndicator()
        if (running === this) setRunning(null)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    /** The real size of the screen as it is turned now, in pixels. */
    fun screenSize(): Pair<Int, Int> = realSize(this)

    fun perform(plan: Plan): Boolean = when (plan) {
        is Plan.Press -> dispatch(GestureDescription.StrokeDescription(pathOf(listOf(plan.at)), 0, plan.ms))
        is Plan.Drag -> if (plan.holdMs > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            holdThenMove(plan)
        } else {
            // Before Android 8 a stroke can't be continued, so the hold is left out.
            dispatch(GestureDescription.StrokeDescription(pathOf(plan.path), 0, plan.moveMs))
        }
    }

    /** A long press that turns into a move, one stroke continued, so the app sees one finger. */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun holdThenMove(plan: Plan.Drag): Boolean {
        val hold = GestureDescription.StrokeDescription(pathOf(listOf(plan.path.first())), 0, plan.holdMs, true)
        return dispatchGesture(
            GestureDescription.Builder().addStroke(hold).build(),
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    val move = hold.continueStroke(pathOf(plan.path), 0, plan.moveMs, false)
                    dispatchGesture(GestureDescription.Builder().addStroke(move).build(), null, null)
                }
            },
            null,
        )
    }

    private fun dispatch(stroke: GestureDescription.StrokeDescription): Boolean =
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)

    private fun pathOf(points: List<LinkControl.Px>): Path = Path().apply {
        moveTo(points.first().x, points.first().y)
        points.drop(1).forEach { lineTo(it.x, it.y) }
    }

    /** Types into the focused field; Android 13+ only, where the service may act as a keyboard. */
    fun type(text: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val input = inputMethod?.currentInputConnection ?: return false
        input.commitText(text, 1, null)
        return true
    }

    fun key(key: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val input = inputMethod?.currentInputConnection ?: return false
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

    /** The pill on top of every app while [name] can control the phone; tapping it stops control. Main thread. */
    fun showIndicator(name: String) {
        hideIndicator()
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics) }
        val pill = TextView(this).apply {
            text = "$name is controlling this phone · Tap to stop"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(14f).toInt(), dp(7f).toInt(), dp(14f).toInt(), dp(7f).toInt())
            background = GradientDrawable().apply {
                cornerRadius = dp(18f)
                setColor(0xE6D32F2F.toInt())
            }
            contentDescription = text
            setOnClickListener { LinkControl.revoke() }
            keepScreenOn = LinkControl.wantsAwake()
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(36f).toInt()
        }
        runCatching { getSystemService(WindowManager::class.java).addView(pill, params) }
            .onSuccess { indicator = pill }
            .onFailure {
                android.util.Log.w(TAG, "No indicator", it)
                // No pill, no control: the person must always see it and be able to stop it.
                LinkControl.revoke()
            }
    }

    /** Keeps the screen on while the pill shows, when the computer asked; the pill's window carries the flag. Main thread. */
    fun keepAwake(on: Boolean) {
        indicator?.keepScreenOn = on
    }

    fun hideIndicator() {
        val view = indicator ?: return
        indicator = null
        runCatching { getSystemService(WindowManager::class.java).removeView(view) }
    }

    companion object {
        private const val TAG = "PhoneControl"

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
            val mine = android.content.ComponentName(context, PhoneControlService::class.java)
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

package com.vkpdeveloper.ftw.otp

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * A new code in a small pill over whatever app is open, so it can be pasted
 * without going home. Needs "Display over other apps"; without it codes show
 * on home only. The window is only as big as the pill and never takes focus,
 * so the app below keeps its keyboard and every touch outside the pill.
 *
 * Never shows over the lock screen or over FTW's home, in any view: there the
 * code waits on home's own line. Hides after [HomeOtp.SHOW_FOR_MS], on Copy,
 * on a swipe up or sideways, when the screen goes off and when home comes back.
 */
object OtpOverApps {
    /**
     * The home screen in front, if any. Each home clears only itself, so an old
     * home torn down after a new one came up can't let the pill over the new one.
     */
    private var frontHome: Any? = null

    fun homeInFront(owner: Any) {
        frontHome = owner
        hide()
    }

    fun homeLeft(owner: Any) {
        if (frontHome === owner) frontHome = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private val timeUp = Runnable { OtpOnHome.dismiss() }
    private var pill: Pill? = null

    /** Main thread only, like every caller: the SMS receiver and the notification listener. */
    fun show(context: Context, home: HomeOtp) {
        hide()
        val app = context.applicationContext
        if (frontHome != null || !Settings.canDrawOverlays(app)) return
        if (app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return
        if (app.getSystemService(PowerManager::class.java)?.isInteractive != true) return
        val left = home.hidesAt - System.currentTimeMillis()
        if (left <= 0) return
        pill = runCatching { Pill(app, home.otp) }.onFailure { it.printStackTrace() }.getOrNull() ?: return
        handler.postDelayed(timeUp, left)
    }

    fun hide() {
        handler.removeCallbacks(timeUp)
        pill?.remove()
        pill = null
    }
}

/** Where a swipe on the pill ends: back in place, or off the screen. */
internal enum class Swipe { BACK, LEFT, RIGHT, UP }

/**
 * Past a third of the pill's width sideways or half its height up, or a fling
 * that way, sends it off. Down never does: the pill has nowhere to go but
 * over the app.
 */
internal fun swipeEnd(dx: Float, dy: Float, vx: Float, vy: Float, width: Int, height: Int, fling: Float): Swipe {
    val sideways = abs(dx) > width / 3f || (abs(vx) > fling && sign(vx) == sign(dx))
    val up = -dy > height / 2f || (vy < -fling && dy < 0)
    return when {
        sideways && abs(dx) >= -dy -> if (dx < 0) Swipe.LEFT else Swipe.RIGHT
        up -> Swipe.UP
        sideways -> if (dx < 0) Swipe.LEFT else Swipe.RIGHT
        else -> Swipe.BACK
    }
}

private class Pill(context: Context, otp: Otp) : LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val screenWidth = context.resources.displayMetrics.widthPixels
    private val restY = statusBarHeight(context) + (8 * context.resources.displayMetrics.density).roundToInt()
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        },
        // Not focusable: the app below keeps the keyboard, and touches outside the pill reach it.
        // No limits: a swipe can carry the pill off the edge of the screen.
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        y = restY
        windowAnimations = android.R.style.Animation_Toast
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fitInsetsTypes = 0
    }
    private val view = SwipeAway(context, onDrag = ::moveTo, onRelease = ::release)
    private var animator: ValueAnimator? = null
    private var removed = false

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) OtpOverApps.hide()
        }
    }

    init {
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        val prefs = Prefs(context)
        // FTW may not have drawn anything yet when the SMS comes in.
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        val dark = prefs.appTheme != AppCompatDelegate.MODE_NIGHT_NO
        // Home's text size, which MainActivity applies the same way.
        val sized = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { fontScale *= prefs.textSizeScale },
        )
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.addView(ComposeView(sized).apply {
            setContent {
                FtwTheme(darkTheme = dark) {
                    OtpPill(otp, onCopy = {
                        com.vkpdeveloper.ftw.analytics.Analytics.use(context, com.vkpdeveloper.ftw.analytics.Analytics.Feature.OTP_COPY, com.vkpdeveloper.ftw.analytics.Analytics.Source.OVER_APPS)
                        OtpOnHome.copy(context, otp)
                        OtpOverApps.hide()
                    })
                }
            }
        })
        windowManager.addView(view, params)
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        ContextCompat.registerReceiver(context, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun remove() {
        if (removed) return
        removed = true
        animator?.cancel()
        runCatching { view.context.unregisterReceiver(screenOff) }
        runCatching { windowManager.removeView(view) }
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
    }

    /** Moves the window itself, so the pill isn't clipped, and fades it as it leaves. */
    private fun moveTo(dx: Float, dy: Float) {
        if (removed) return
        params.x = dx.roundToInt()
        params.y = restY + dy.roundToInt()
        val gone = max(abs(dx) / max(view.width, 1), -dy / (restY + view.height))
        view.alpha = 1f - gone.coerceIn(0f, 1f)
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun release(dx: Float, dy: Float, vx: Float, vy: Float) {
        val fling = ViewConfiguration.get(view.context).scaledMinimumFlingVelocity * 8f
        val end = swipeEnd(dx, dy, vx, vy, view.width, view.height, fling)
        val (toX, toY) = when (end) {
            Swipe.BACK -> 0f to 0f
            Swipe.LEFT -> -(screenWidth + view.width) / 2f to dy
            Swipe.RIGHT -> (screenWidth + view.width) / 2f to dy
            Swipe.UP -> dx to -(restY + view.height).toFloat()
        }
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (end == Swipe.BACK) 200L else 160L
            addUpdateListener {
                val t = it.animatedValue as Float
                moveTo(dx + (toX - dx) * t, dy + (toY - dy) * t)
            }
            if (end != Swipe.BACK) {
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) = OtpOnHome.dismiss()
                })
            }
            start()
        }
    }

    private companion object {
        /** Even while the app in front hides the status bar, so the pill keeps one place. */
        fun statusBarHeight(context: Context): Int {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    val insets = context.getSystemService(WindowManager::class.java).currentWindowMetrics.windowInsets
                    return insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
                }
            }
            @SuppressLint("DiscouragedApi", "InternalInsetsDefinition")
            val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
            return if (id > 0) context.resources.getDimensionPixelSize(id) else 0
        }
    }
}

/**
 * Hands taps to the pill (Copy) until the finger travels, then drags the
 * pill. Raw screen positions, because the window moves under the finger.
 */
@SuppressLint("ViewConstructor")
private class SwipeAway(
    context: Context,
    private val onDrag: (dx: Float, dy: Float) -> Unit,
    private val onRelease: (dx: Float, dy: Float, vx: Float, vy: Float) -> Unit,
) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var velocity: VelocityTracker? = null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = event.rawX
            downY = event.rawY
            dragging = false
            velocity?.recycle()
            velocity = VelocityTracker.obtain()
        }
        val onScreen = MotionEvent.obtain(event).apply { setLocation(event.rawX, event.rawY) }
        velocity?.addMovement(onScreen)
        onScreen.recycle()

        val dx = event.rawX - downX
        // Down only resists: the pill leaves upwards or sideways.
        val dy = minOf(event.rawY - downY, 0f)
        if (!dragging && event.actionMasked == MotionEvent.ACTION_MOVE && (abs(dx) > slop || -dy > slop)) {
            dragging = true
            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
        }
        if (!dragging) {
            super.dispatchTouchEvent(event)
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> onDrag(dx, dy)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val tracker = velocity
                tracker?.computeCurrentVelocity(1000)
                onRelease(dx, dy, tracker?.xVelocity ?: 0f, tracker?.yVelocity ?: 0f)
                tracker?.recycle()
                velocity = null
                dragging = false
            }
        }
        return true
    }
}

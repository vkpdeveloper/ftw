package com.vkpdeveloper.ftw.assistant

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isDefaultLauncher
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class AssistantOverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs by lazy { Prefs(this) }
    private val sharedPrefs by lazy { getSharedPreferences("com.vkpdeveloper.ftw", MODE_PRIVATE) }
    private val windows by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }
    private var marker: AssistantMarkerView? = null
    private var idle: Job? = null
    private var reveal: Job? = null
    private var stopping = false
    private val homeChanged =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!enabled(this@AssistantOverlayService)) {
                    removeMarker()
                    stopSelf()
                } else if (intent.action == REFRESH) {
                    refreshMarker()
                }
            }
        }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "ASSISTANT_ENABLED") {
            if (!stopping && !enabled(this)) {
                stopSelf()
            }
        }
        // The marker reads theme and ink when drawn, so a change rebuilds it.
        if ((key == "APP_THEME" || key == "APP_INK") && marker != null) {
            removeMarker()
            showMarker()
            refreshMarker()
        }
    }

    override fun onCreate() {
        super.onCreate()
        enterForeground()
        sharedPrefs.registerOnSharedPreferenceChangeListener(listener)
        ContextCompat.registerReceiver(
            this,
            homeChanged,
            IntentFilter(HOME_CHANGED).apply { addAction(REFRESH) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun enterForeground() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        // Minimum importance keeps it out of the status bar. Android lowers an existing
        // channel's importance unless the user changed it.
        if (Build.VERSION.SDK_INT >= 26)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Assistant", NotificationManager.IMPORTANCE_MIN)
            )
        val open =
            PendingIntent.getActivity(
                this,
                0,
                AssistantActivity.intent(this),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val stop =
            PendingIntent.getService(
                this,
                1,
                Intent(this, javaClass).setAction(STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val hidden = hiddenNow()
        val toggle =
            PendingIntent.getService(
                this,
                2,
                Intent(this, javaClass).setAction(if (hidden) SHOW else HIDE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val notification =
            NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_assistant_mic)
                .setContentTitle("FTW assistant")
                .setContentText(if (hidden) "Hidden for now" else "Tap the floating button to speak")
                .setContentIntent(open)
                .addAction(0, "Speak", open)
                .addAction(0, if (hidden) "Show" else "Hide 1 hour", toggle)
                .addAction(0, "Turn off", stop)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .setSilent(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .build()
        ServiceCompat.startForeground(
            this,
            731,
            notification,
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            HIDE -> prefs.assistantHiddenUntil = System.currentTimeMillis() + HIDE_FOR
            SHOW -> prefs.assistantHiddenUntil = 0L
        }
        enterForeground()
        if (intent?.action == STOP) {
            stopping = true
            prefs.assistantEnabled = false
            scope.launch {
                try {
                    AppConfigStore.snapshotNow(this@AssistantOverlayService)
                } finally {
                    stopSelf()
                }
            }
            return START_NOT_STICKY
        }
        if (!enabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (marker == null) showMarker()
        refreshMarker()
        return START_STICKY
    }

    // Dragging uses physical screen positions; deliberate gestures dispatch performClick.
    @SuppressLint("RtlHardcoded", "ClickableViewAccessibility")
    private fun showMarker() {
        val size = (48 * resources.displayMetrics.density).roundToInt()
        @Suppress("DEPRECATION")
        val type =
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE
        val params =
            WindowManager.LayoutParams(
                    size,
                    size,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT,
                )
                .apply {
                    gravity = Gravity.TOP or Gravity.LEFT
                    x = if (prefs.assistantOnLeft) 0 else maxX(size)
                    y = maxY(size) * prefs.assistantHeightPercent / 100
                }
        val view =
            AssistantMarkerView(this).apply {
                onLeft = prefs.assistantOnLeft
                setOnClickListener {
                    if (enabled(this@AssistantOverlayService)) {
                        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        startActivity(AssistantActivity.intent(this@AssistantOverlayService))
                    } else {
                        removeMarker()
                        stopSelf()
                    }
                }
            }
        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        var dragged = false
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    originX = params.x
                    originY = params.y
                    dragged = false
                    idle?.cancel()
                    view.retract(false)
                    // So the capsule finds the speech check already done.
                    OnDeviceSpeech.warm(this)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (dx * dx + dy * dy > slop * slop) dragged = true
                    if (dragged) {
                        params.x =
                            (originX + event.rawX - downX).roundToInt().coerceIn(0, maxX(size))
                        params.y =
                            (originY + event.rawY - downY).roundToInt().coerceIn(0, maxY(size))
                        updateMarker(view, params)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragged) {
                        prefs.assistantOnLeft = params.x < maxX(size) / 2
                        prefs.assistantHeightPercent =
                            (100f * params.y / maxY(size).coerceAtLeast(1)).roundToInt()
                        params.x = if (prefs.assistantOnLeft) 0 else maxX(size)
                        view.onLeft = prefs.assistantOnLeft
                        updateMarker(view, params)
                        scope.launch { AppConfigStore.snapshotNow(this@AssistantOverlayService) }
                    }
                    scheduleRetraction()
                }
                MotionEvent.ACTION_CANCEL -> scheduleRetraction()
            }
            view.handleTouch(event, dragged)
            true
        }
        try {
            windows.addView(view, params)
            marker = view
        } catch (error: RuntimeException) {
            android.util.Log.w("FtwAssistant", "Couldn't show the assistant marker", error)
            stopSelf()
        }
    }

    private fun updateMarker(view: AssistantMarkerView, params: WindowManager.LayoutParams) {
        try {
            windows.updateViewLayout(view, params)
        } catch (_: RuntimeException) {
            stopSelf()
        }
    }

    private fun maxX(size: Int) = (resources.displayMetrics.widthPixels - size).coerceAtLeast(0)

    private fun maxY(size: Int) =
        (resources.displayMetrics.heightPixels - size * 2).coerceAtLeast(0)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        removeMarker()
        if (enabled(this)) {
            showMarker()
            refreshMarker()
        }
    }

    private fun hiddenNow() = System.currentTimeMillis() < prefs.assistantHiddenUntil

    private fun refreshMarker() {
        idle?.cancel()
        reveal?.cancel()
        val snoozed = hiddenNow()
        if (snoozed) {
            reveal = scope.launch {
                delay(prefs.assistantHiddenUntil - System.currentTimeMillis())
                enterForeground()
                refreshMarker()
            }
        }
        val away = hidden() || snoozed
        if (away) marker?.cancelGesture()
        marker?.let { view ->
            view.visibility = if (away) View.INVISIBLE else View.VISIBLE
            // An invisible view's window still takes touches; let them reach the app below.
            val params = view.layoutParams as? WindowManager.LayoutParams ?: return@let
            val flags =
                if (away) params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                else params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (flags != params.flags) {
                params.flags = flags
                updateMarker(view, params)
            }
        }
        if (!away) {
            marker?.retract(false)
            scheduleRetraction()
        }
    }

    private fun scheduleRetraction() {
        idle?.cancel()
        idle = scope.launch {
            delay(3000)
            if (!hidden()) marker?.retract(true)
        }
    }

    private fun removeMarker() {
        idle?.cancel()
        reveal?.cancel()
        marker?.let {
            it.cancelGesture()
            runCatching { windows.removeView(it) }
        }
        marker = null
    }

    override fun onDestroy() {
        removeMarker()
        sharedPrefs.unregisterOnSharedPreferenceChangeListener(listener)
        unregisterReceiver(homeChanged)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        // Android broadcasts this when default apps change; its constant is not in the public SDK.
        internal const val HOME_CHANGED = "android.intent.action.ACTION_PREFERRED_ACTIVITY_CHANGED"
        private const val CHANNEL = "ftw_assistant"
        private const val STOP = "assistant.stop"
        private const val HIDE = "assistant.hide"
        private const val SHOW = "assistant.show"
        private const val HIDE_FOR = 60 * 60 * 1000L
        private const val REFRESH = "com.vkpdeveloper.ftw.assistant.REFRESH"
        private var sessionVisible = false
        private var chatOpen = false

        private fun hidden() = sessionVisible || chatOpen

        internal fun setSessionVisible(context: Context, visible: Boolean) {
            sessionVisible = visible
            context.sendBroadcast(Intent(REFRESH).setPackage(context.packageName))
        }

        /** The chat page hides the tab, which would sit on its answer text (C38). */
        fun setChatOpen(context: Context, open: Boolean) {
            if (chatOpen == open) return
            chatOpen = open
            context.sendBroadcast(Intent(REFRESH).setPackage(context.packageName))
        }

        fun enabled(context: Context): Boolean =
            Prefs(context).let {
                it.assistantEnabled &&
                    com.vkpdeveloper.ftw.ai.AiGate.cloudAllowed(context) &&
                    Settings.canDrawOverlays(context) &&
                    context.isDefaultLauncher()
            }

        /** Called only from a visible FTW activity, never a boot/background receiver. */
        fun sync(context: Context): Boolean {
            val intent = Intent(context, AssistantOverlayService::class.java)
            return if (enabled(context)) {
                try {
                    ContextCompat.startForegroundService(context, intent)
                    true
                } catch (error: RuntimeException) {
                    android.util.Log.w("FtwAssistant", "Couldn't start the assistant marker", error)
                    context.stopService(intent)
                    false
                }
            } else {
                // A pending start must reach startForeground before it can stop. A refresh
                // stops an existing service; a not-yet-created service checks enabled on start.
                context.sendBroadcast(Intent(REFRESH).setPackage(context.packageName))
                false
            }
        }
    }
}

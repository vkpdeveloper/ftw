package com.vkpdeveloper.ftw.link

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat

/**
 * Confirms CalmOS's own screen-share dialog for the person, so a paired
 * computer's share starts without a tap on the phone each time.
 *
 * Android gives an app no way to skip the MediaProjection dialog
 * ([ScreenMirror.captureIntent]); what it allows is for an accessibility
 * service to press it the way a person would. CalmOS's one accessibility
 * service ([PhoneControlService]) does that here, full build only, and only
 * while CalmOS waits for that dialog ([ScreenMirror.request] is set, which only
 * a paired computer's share does), and never while Dev Mode's hand recording
 * ([DevRecorder]) asks or records. It looks only at System UI windows, and only
 * at a dialog that names CalmOS, so it never presses any other dialog.
 *
 * Android 14 and later show "Share your screen with CalmOS?" with a choice of
 * entire screen or one app. One app would open an app picker instead of
 * sharing, so the choice is set to entire screen first, then "Share screen" is
 * pressed. Older versions have one "Start now" button.
 *
 * The dialog is known by AOSP's ids or, where a phone maker draws it with
 * other ids or none, by its shape ([ScreenConsentMatch]). Each share gets its
 * own wait, measured in time ([ScreenConsentMatch.Attempt]): System UI's own
 * events (a heads-up, the status bar) never use it up, and a share whose
 * dialog was never pressed can't stop later shares from being pressed.
 */
object ScreenConsentTap {
    private const val TAG = "ScreenConsentTap"
    private const val SYSTEM_UI = ScreenConsentMatch.SYSTEM_UI

    /** The extra events the service listens to while a share waits for its dialog. */
    const val EVENTS = AccessibilityEvent.TYPE_WINDOWS_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED

    private const val RETRY_MS = 250L
    private const val TAP_MS = 40L

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /**
     * The share waiting now and its own [ScreenConsentMatch.Attempt]. A new share always gets a
     * new one, so a share whose dialog was never found can't stop the next ones being pressed.
     */
    @Volatile private var waitingFor: ScreenMirror.Request? = null
    @Volatile private var attempt: ScreenConsentMatch.Attempt? = null
    private var unlock: BroadcastReceiver? = null

    fun attach(service: AccessibilityService) {
        registerUnlock(service)
    }

    fun detach(service: AccessibilityService) {
        main.removeCallbacksAndMessages(this)
        unlock?.let { receiver -> runCatching { service.unregisterReceiver(receiver) } }
        unlock = null
    }

    /**
     * A share now waits for its dialog ([ScreenConsentActivity] is about to show it): listen for
     * window changes, and look for the dialog until it is pressed or the wait runs out.
     */
    fun armed() {
        main.post {
            attemptFor(ScreenMirror.request ?: return@post, fresh = true)
            val service = PhoneControlService.running ?: run {
                Log.i(TAG, "The accessibility service is off, so the share dialog is left to the person")
                return@post
            }
            service.refreshEvents()
            schedule(service, 0)
        }
    }

    /** The share stopped waiting: back to the base events. */
    fun disarmed() {
        main.removeCallbacksAndMessages(this)
        main.post {
            if (ScreenMirror.request == null) {
                waitingFor = null
                attempt = null
            }
            PhoneControlService.running?.refreshEvents()
        }
    }

    fun onEvent(service: AccessibilityService, event: AccessibilityEvent) {
        if (ScreenMirror.request == null) return
        if (event.packageName?.toString() != SYSTEM_UI && event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return
        // Events only make it look sooner; they don't use up the wait.
        confirm(service)
    }

    private fun schedule(service: AccessibilityService, delay: Long) {
        androidx.core.os.HandlerCompat.postDelayed(main, {
            val pending = ScreenMirror.request ?: return@postDelayed
            confirm(service)
            if (!attemptFor(pending).expired(SystemClock.uptimeMillis())) schedule(service, RETRY_MS)
            else Log.i(TAG, "No screen-share dialog to press")
        }, this, delay)
    }

    /** [pending]'s attempt, a new one when [pending] is a new share or [fresh] (its dialog is shown again). */
    private fun attemptFor(pending: ScreenMirror.Request, fresh: Boolean = false): ScreenConsentMatch.Attempt {
        val current = attempt
        if (!fresh && current != null && waitingFor === pending) return current
        return ScreenConsentMatch.Attempt(SystemClock.uptimeMillis()).also {
            waitingFor = pending
            attempt = it
        }
    }

    /** Presses the dialog for the pending share, if it shows and may be pressed now. True when it pressed. */
    private fun confirm(service: AccessibilityService): Boolean {
        val pending = ScreenMirror.request ?: return false
        // Only for a computer's mirror: never while Dev Mode's hand recording asks or runs, whose dialog is the person's to answer.
        // busy() holds for as long as the recording's dialog screen is alive, not only while its ask is fresh.
        if (!DevRecordRules.mayAutoPress(mirrorWaiting = true, recordingBusy = DevRecorder.busy())) return false
        val tries = attemptFor(pending)
        val now = SystemClock.uptimeMillis()
        if (!tries.mayPress(now)) return false
        val name = service.applicationInfo.loadLabel(service.packageManager).toString()
        val roots = systemRoots(service)
        val dialog = roots.firstOrNull { ScreenConsentMatch.isConsentDialog(it, name) } ?: return false
        // Entire screen, not one app: set the choice first, then press start on a later look.
        ScreenConsentMatch.entireScreenPress(roots, dialog)?.let { choice ->
            if (tries.mayChoose(now) && press(service, choice as NodeView, tap = false)) tries.chose(now)
            return false
        }
        val start = ScreenConsentMatch.startButton(dialog) as NodeView? ?: return false
        val tap = tries.tapInstead
        if (!press(service, start, tap)) return false
        tries.pressed(now)
        Log.i(TAG, "Pressed the screen-share dialog's start button" + if (tap) " (tap)" else "")
        return true
    }

    internal fun isStartText(text: String): Boolean = ScreenConsentMatch.isStartText(text)

    /** The System UI windows on screen, the active one included. */
    private fun systemRoots(service: AccessibilityService): List<NodeView> {
        val roots = runCatching { service.windows.mapNotNull { it.root } }.getOrDefault(emptyList()) +
            listOfNotNull(runCatching { service.rootInActiveWindow }.getOrNull())
        return roots.filter { it.packageName?.toString() == SYSTEM_UI }.distinct().map { NodeView(it, null) }
    }

    /** A node of a window for [ScreenConsentMatch], read from Android as it is asked for. */
    private class NodeView(val info: AccessibilityNodeInfo, parentView: NodeView?) : ScreenConsentMatch.Node {
        override val text: String? get() = info.text?.toString()
        override val description: String? get() = info.contentDescription?.toString()
        override val viewId: String? get() = info.viewIdResourceName
        override val className: String? get() = info.className?.toString()
        override val clickable: Boolean get() = info.isClickable
        override val enabled: Boolean get() = info.isEnabled
        override val parent: ScreenConsentMatch.Node? by lazy { parentView ?: info.parent?.let { NodeView(it, null) } }
        override val children: List<ScreenConsentMatch.Node> by lazy {
            (0 until info.childCount).mapNotNull { i -> info.getChild(i)?.let { NodeView(it, this) } }
        }
    }

    /**
     * ACTION_CLICK, and a tap on its centre if Android ignores that. With [tap], a tap straight
     * away: an earlier click said it worked but the dialog stayed.
     */
    private fun press(service: AccessibilityService, node: NodeView, tap: Boolean): Boolean {
        if (!tap && node.info.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val bounds = Rect().also { node.info.getBoundsInScreen(it) }
        if (bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, TAP_MS)
        return runCatching { service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null) }
            .getOrDefault(false)
    }

    /**
     * Android 15 stops screen capture when the phone locks, so a share asked for while locked
     * shows its dialog again on unlock, where it is pressed as above.
     */
    private fun registerUnlock(service: AccessibilityService) {
        if (unlock != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != Intent.ACTION_USER_PRESENT) return
                ScreenMirror.request ?: return
                val app = service.applicationContext
                runCatching { app.startActivity(Intent(app, ScreenConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { Log.i(TAG, "Could not show the share dialog again on unlock", it) }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(service, receiver, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED)
            unlock = receiver
        }.onFailure { Log.i(TAG, "Could not listen for unlock", it) }
    }
}

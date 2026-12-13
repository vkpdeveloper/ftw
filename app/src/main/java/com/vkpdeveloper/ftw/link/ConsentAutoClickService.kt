package com.vkpdeveloper.ftw.link

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat

/**
 * Auto-confirms CalmOS's own screen-share consent dialog, so no one has to
 * tap "Share screen" by hand each time a paired computer asks to see the
 * phone.
 *
 * Android gives a normal app no way to skip the MediaProjection consent
 * dialog ([ScreenMirror.captureIntent]): on a stock, unrooted phone the
 * system dialog must appear. What Android does allow is for an accessibility
 * service to click it, the same way a person would. This service does only
 * that, and only while CalmOS is actually waiting for consent
 * ([ScreenMirror.request] is set), so it never touches any other dialog.
 *
 * Kept apart from [PhoneControlService] and
 * [com.vkpdeveloper.ftw.helper.MyAccessibilityService] on purpose: this one
 * needs to read the system dialog's window
 * (res/xml/consent_auto_click_service_config.xml sets canRetrieveWindowContent
 * and flagRetrieveInteractiveWindows), a reach the other two deliberately do
 * not have. Turning this one off leaves the others.
 *
 * It reads no app content and sends nothing anywhere: on each window change,
 * while a share is pending, it looks only at the system UI window for the
 * consent dialog's button and clicks it.
 */
class ConsentAutoClickService : AccessibilityService() {

    /** The request a dialog has already been confirmed for, so it's clicked once. */
    @Volatile private var handledRequest: ScreenMirror.Request? = null

    /** Clicks tried for the current request, capped so a stuck dialog doesn't loop forever. */
    private var attempts = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = this
        registerUnlockReceiver()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (running === this) running = null
        unregisterUnlockReceiver()
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> maybeConfirm()
            else -> Unit
        }
    }

    override fun onInterrupt() = Unit

    /**
     * Confirms the consent dialog when one is up and CalmOS is waiting for it.
     * A no-op whenever nothing is pending, so unrelated dialogs are never
     * touched.
     */
    private fun maybeConfirm() {
        val pending = ScreenMirror.request
        if (pending == null) {
            // Nothing waiting: forget the last request so the next share is clicked afresh.
            handledRequest = null
            attempts = 0
            return
        }
        if (pending !== handledRequest) {
            handledRequest = pending
            attempts = 0
        }
        if (attempts >= MAX_ATTEMPTS) return
        attempts++

        val button = findConsentButton() ?: return
        // Clicked: don't click this request's dialog again unless it returns.
        if (clickNode(button)) attempts = MAX_ATTEMPTS
    }

    /**
     * The positive button of the system's MediaProjection dialog, or null if
     * it isn't up. Found first by its stable id and then, across versions and
     * languages, by the button text. Only system UI windows are searched.
     */
    private fun findConsentButton(): AccessibilityNodeInfo? {
        val roots = windows.mapNotNull { it.root }.filter { it.packageName == SYSTEM_UI }
        for (root in roots) {
            root.findAccessibilityNodeInfosByViewId(BUTTON_ID)
                .firstOrNull { it.isClickable || it.isEnabled }
                ?.let { return it }
            for (label in BUTTON_TEXT) {
                root.findAccessibilityNodeInfosByText(label)
                    .firstNotNullOfOrNull(::clickableSelfOrParent)
                    ?.let { return it }
            }
        }
        return null
    }

    /** The node itself if it takes clicks, else its nearest clickable parent. */
    private fun clickableSelfOrParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < MAX_CLIMB) {
            if (current.isClickable) return current
            current = current.parent
            depth++
        }
        return null
    }

    /**
     * Clicks [node] with ACTION_CLICK, and if the system ignores that, taps
     * its centre with a dispatched gesture (what [PhoneControlService] does
     * for the computer). True when either was accepted.
     */
    private fun clickNode(node: AccessibilityNodeInfo): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        return tapCentre(node)
    }

    private fun tapCentre(node: AccessibilityNodeInfo): Boolean {
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        if (bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, TAP_MS)
        return runCatching {
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }.getOrDefault(false)
    }

    // ---- Optional: re-show consent when the phone is unlocked --------------
    //
    // Android 15 (QPR1+) stops screen projection whenever the screen locks, so
    // a share can't survive a lock and has to be asked for again on unlock.
    // This receiver re-shows the consent screen on unlock *only when a share
    // is already pending* ([ScreenMirror.request] set); the click above then
    // confirms it. It is registered at runtime because ACTION_USER_PRESENT is
    // unreliable for manifest receivers on Android 8+, and it stays inert
    // until a request exists.
    //
    // It does not by itself re-arm a share that was dropped on lock: that
    // needs a "this computer still wants the screen" flag kept in the link
    // layer (LinkControl/LinkService), which is intentionally out of scope for
    // this change. Left here as the hook to build that on.

    private var unlockReceiver: BroadcastReceiver? = null

    private fun registerUnlockReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != Intent.ACTION_USER_PRESENT) return
                ScreenMirror.request ?: return
                // Re-show the same consent the computer is still waiting on.
                val consent = Intent(applicationContext, ScreenConsentActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { applicationContext.startActivity(consent) }
                    .onFailure { Log.i(TAG, "Could not re-show consent on unlock", it) }
            }
        }
        unlockReceiver = receiver
        runCatching {
            ContextCompat.registerReceiver(
                this,
                receiver,
                IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.onFailure { Log.i(TAG, "Could not register unlock receiver", it) }
    }

    private fun unregisterUnlockReceiver() {
        unlockReceiver?.let { r -> runCatching { unregisterReceiver(r) } }
        unlockReceiver = null
    }

    companion object {
        private const val TAG = "ConsentAutoClick"
        private const val SYSTEM_UI = "com.android.systemui"
        private const val BUTTON_ID = "android:id/button1"
        private const val MAX_ATTEMPTS = 8
        private const val MAX_CLIMB = 6
        private const val TAP_MS = 40L

        /** English defaults; the id above is the version- and language-proof match. */
        private val BUTTON_TEXT = listOf("Share screen", "Start now", "Start recording", "Share", "Allow")

        @Volatile
        var running: ConsentAutoClickService? = null
            private set
    }
}

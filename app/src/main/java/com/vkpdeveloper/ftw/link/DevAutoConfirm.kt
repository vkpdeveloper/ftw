package com.vkpdeveloper.ftw.link

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.os.HandlerCompat

/**
 * Presses Install on Android's own Install screen for an app Dev Mode is
 * installing ([DevInstall]), so an agent's first install needs no tap. The
 * person asked for this when turning on Dev Mode.
 *
 * Only while CalmOS waits on that install, only in Android's package
 * installer (never Play Protect, which is Google Play's, nor Settings), only
 * on a screen that names the app being installed, and only its Install or
 * Update button. Anything else the installer asks (allow installs from
 * CalmOS, scan the app) stays with the person.
 */
object DevAutoConfirm {
    private const val TAG = "DevAutoConfirm"
    internal val INSTALLERS = setOf("com.google.android.packageinstaller", "com.android.packageinstaller")

    /** The extra events the accessibility service listens to while an install waits. */
    const val EVENTS = AccessibilityEvent.TYPE_WINDOWS_CHANGED or AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED

    /** The buttons pressed, matched whole and in lower case. English, as the installer's own ids differ by version. */
    internal val BUTTONS = setOf("install", "update", "reinstall", "install update")

    private const val WAIT_MS = 90_000L
    private const val RETRY_MS = 300L
    private const val AGAIN_MS = 2_500L
    private const val MAX_CLIMB = 6

    /** One install waiting for its Install press; [allowed] is whether the agent that sent it may still act. */
    private class Pending(val pkg: String, val label: String, val token: String, val since: Long, val allowed: () -> Boolean) {
        @Volatile var pressedAt = 0L
        val live: Boolean get() = SystemClock.uptimeMillis() - since < WAIT_MS
    }

    /** Installs waiting, by token, so one install doesn't take another's place. */
    private val pending = java.util.concurrent.ConcurrentHashMap<String, Pending>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    val armed: Boolean get() = pending.values.any { it.live }

    fun arm(pkg: String, label: String, token: String, allowed: () -> Boolean) {
        pending[token] = Pending(pkg, label, token, SystemClock.uptimeMillis(), allowed)
        main.post { PhoneControlService.running?.refreshEvents() }
        main.removeCallbacksAndMessages(this)
        schedule(RETRY_MS)
    }

    fun done(token: String) {
        if (pending.remove(token) == null) return
        if (pending.isEmpty()) main.removeCallbacksAndMessages(this)
        main.post { PhoneControlService.running?.refreshEvents() }
    }

    /** Stops pressing for the installs whose agent may no longer act (one computer's Stop); the rest go on. */
    fun prune() {
        pending.values.filter { !it.live || !it.allowed() }.forEach { pending.remove(it.token) }
        if (pending.isEmpty()) main.removeCallbacksAndMessages(this)
        main.post { PhoneControlService.running?.refreshEvents() }
    }

    /** Stops pressing for every install: Dev Mode went off. The Install screen stays the person's. */
    fun cancel() {
        pending.clear()
        main.removeCallbacksAndMessages(this)
        main.post { PhoneControlService.running?.refreshEvents() }
    }

    fun onEvent(service: AccessibilityService, event: AccessibilityEvent) {
        if (!armed) return
        val pkg = event.packageName?.toString()
        if (pkg !in INSTALLERS && event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return
        confirm(service)
    }

    private fun schedule(delay: Long) {
        HandlerCompat.postDelayed(main, {
            val service = PhoneControlService.running
            if (!armed) {
                service?.refreshEvents()
                return@postDelayed
            }
            if (service != null) confirm(service)
            schedule(RETRY_MS * 2)
        }, this, delay)
    }

    private fun confirm(service: AccessibilityService) {
        if (!DevMode.enabled(service)) return cancel()
        // An install whose agent was stopped, or whose wait ran out, is no longer pressed.
        pending.values.filter { !it.live || !it.allowed() }.forEach { pending.remove(it.token) }
        if (pending.isEmpty()) return
        val root = installerRoot(service) ?: return
        val wait = pending.values.firstOrNull { namesApp(root, it) } ?: return
        if (SystemClock.uptimeMillis() - wait.pressedAt < AGAIN_MS) return
        val button = installButton(root) ?: return
        if (press(service, button)) {
            wait.pressedAt = SystemClock.uptimeMillis()
            Log.i(TAG, "Pressed Install for ${wait.pkg}")
        }
    }

    private fun installerRoot(service: AccessibilityService): AccessibilityNodeInfo? {
        val roots = runCatching { service.windows.mapNotNull { it.root } }.getOrDefault(emptyList()) +
            listOfNotNull(runCatching { service.rootInActiveWindow }.getOrNull())
        return roots.firstOrNull { it.packageName?.toString() in INSTALLERS }
    }

    /** Whether the installer's screen is about this app: its name, or its package, is on it. */
    private fun namesApp(root: AccessibilityNodeInfo, wait: Pending): Boolean {
        if (wait.label.isNotBlank() && root.findAccessibilityNodeInfosByText(wait.label).isNotEmpty()) return true
        return root.findAccessibilityNodeInfosByText(wait.pkg).isNotEmpty()
    }

    private fun installButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        root.findAccessibilityNodeInfosByViewId("android:id/button1").firstOrNull { it.isEnabled && isInstall(it.text?.toString()) }?.let { return it }
        return find(root, 0)
    }

    private fun find(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 30) return null
        if (node.isEnabled && isInstall(node.text?.toString() ?: node.contentDescription?.toString())) clickable(node)?.let { return it }
        for (i in 0 until node.childCount) node.getChild(i)?.let { child -> find(child, depth + 1)?.let { return it } }
        return null
    }

    internal fun isInstall(text: String?): Boolean = text != null && text.trim().lowercase() in BUTTONS

    private fun clickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < MAX_CLIMB) {
            if (current.isClickable) return current
            current = current.parent
            depth++
        }
        return null
    }

    private fun press(service: AccessibilityService, node: AccessibilityNodeInfo): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        if (bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 40)
        return runCatching { service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null) }.getOrDefault(false)
    }
}

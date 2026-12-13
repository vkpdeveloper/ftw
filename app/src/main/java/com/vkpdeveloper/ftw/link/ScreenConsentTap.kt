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
 * a paired computer's share does). It looks only at System UI windows, and only
 * at a dialog that names CalmOS, so it never presses any other dialog.
 *
 * Android 14 and later show "Share your screen with CalmOS?" with a choice of
 * entire screen or one app. One app would open an app picker instead of
 * sharing, so the choice is set to entire screen first, then "Share screen" is
 * pressed. Older versions have one "Start now" button.
 */
object ScreenConsentTap {
    private const val TAG = "ScreenConsentTap"
    private const val SYSTEM_UI = "com.android.systemui"

    /** The extra events the service listens to while a share waits for its dialog. */
    const val EVENTS = AccessibilityEvent.TYPE_WINDOWS_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED

    /** Android 14+'s start button, then the older AlertDialog's positive button. */
    private val START_IDS = listOf("$SYSTEM_UI:id/button_start", "android:id/button1")
    private val CANCEL_IDS = listOf("$SYSTEM_UI:id/button_cancel", "android:id/button2")
    private val MODE_IDS = listOf("$SYSTEM_UI:id/screen_share_mode_options", "$SYSTEM_UI:id/screen_share_mode_spinner")

    /** Start buttons' text, matched whole so "Share" never hits "Share entire screen". English; the ids above come first. */
    internal val START_TEXT = setOf("share screen", "start now", "start", "share", "start recording", "allow")

    /** Words for the entire-screen choice, and for the one-app choice that must not stay picked. */
    private val ENTIRE_WORDS = listOf("entire screen", "whole screen", "full screen")
    private val ONE_APP_WORDS = listOf("one app", "single app", "an app")

    private const val MAX_TRIES = 24
    private const val RETRY_MS = 250L
    private const val MAX_CLIMB = 6
    private const val TAP_MS = 40L

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** The request the dialog was pressed for, so each request is pressed once. */
    @Volatile private var handled: ScreenMirror.Request? = null
    @Volatile private var tries = 0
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
     * window changes, and look for the dialog a few times in case no event comes.
     */
    fun armed() {
        val service = PhoneControlService.running ?: return
        main.post { service.refreshEvents() }
        schedule(service, 0)
    }

    /** The share stopped waiting: back to the base events. */
    fun disarmed() {
        main.removeCallbacksAndMessages(this)
        main.post { PhoneControlService.running?.refreshEvents() }
    }

    fun onEvent(service: AccessibilityService, event: AccessibilityEvent) {
        if (ScreenMirror.request == null) return
        if (event.packageName?.toString() != SYSTEM_UI && event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return
        confirm(service)
    }

    private fun schedule(service: AccessibilityService, delay: Long) {
        androidx.core.os.HandlerCompat.postDelayed(main, {
            if (ScreenMirror.request == null) return@postDelayed
            if (!confirm(service) && tries < MAX_TRIES) schedule(service, RETRY_MS)
        }, this, delay)
    }

    /** Presses the dialog once for the pending request. True once it is pressed (or nothing waits). */
    private fun confirm(service: AccessibilityService): Boolean {
        val pending = ScreenMirror.request ?: run {
            handled = null
            tries = 0
            return true
        }
        if (pending === handled) return true
        tries++
        if (tries > MAX_TRIES) return true
        val dialog = dialogRoot(service) ?: return false
        if (pickEntireScreen(service, dialog)) return false // the choice changed; press on the next look
        val start = startButton(dialog) ?: return false
        if (!press(service, start)) return false
        handled = pending
        tries = 0
        Log.i(TAG, "Confirmed the screen-share dialog")
        return true
    }

    /** The System UI window that is CalmOS's screen-share dialog, or null. */
    private fun dialogRoot(service: AccessibilityService): AccessibilityNodeInfo? {
        val name = service.applicationInfo.loadLabel(service.packageManager).toString()
        val roots = runCatching { service.windows.mapNotNull { it.root } }.getOrDefault(emptyList()) +
            listOfNotNull(runCatching { service.rootInActiveWindow }.getOrNull())
        return roots.firstOrNull { root ->
            root.packageName?.toString() == SYSTEM_UI &&
                (START_IDS + CANCEL_IDS).any { root.findAccessibilityNodeInfosByViewId(it).isNotEmpty() } &&
                namesApp(root, name)
        }
    }

    /** Whether the dialog's text names CalmOS ([name] is "CalmOS", or "CalmOS debug" in debug builds). */
    private fun namesApp(root: AccessibilityNodeInfo, name: String): Boolean {
        if (root.findAccessibilityNodeInfosByText(name).isNotEmpty()) return true
        val short = name.substringBefore(' ')
        return short.isNotBlank() && root.findAccessibilityNodeInfosByText(short).isNotEmpty()
    }

    /**
     * On Android 14+, sets the share to the entire screen when one app is picked. Opens the
     * choice, then presses the entire-screen item. True when it pressed something.
     */
    private fun pickEntireScreen(service: AccessibilityService, dialog: AccessibilityNodeInfo): Boolean {
        // The list of choices is open (a popup, often its own window): press entire screen.
        val roots = runCatching { service.windows.mapNotNull { it.root } }.getOrDefault(emptyList()) + dialog
        for (root in roots) {
            if (root.packageName?.toString() != SYSTEM_UI) continue
            val item = ENTIRE_WORDS.firstNotNullOfOrNull { words ->
                root.findAccessibilityNodeInfosByText(words).firstOrNull { node -> inList(node) }
            }
            if (item != null) return press(service, clickable(item) ?: item)
        }
        val mode = MODE_IDS.firstNotNullOfOrNull { dialog.findAccessibilityNodeInfosByViewId(it).firstOrNull() } ?: return false
        val picked = textOf(mode)
        if (picked.isEmpty() || ENTIRE_WORDS.any { picked.contains(it) }) return false
        if (ONE_APP_WORDS.none { picked.contains(it) }) return false
        return press(service, clickable(mode) ?: mode)
    }

    /** Whether [node] sits in a list of choices, not in the dialog's own spinner. */
    private fun inList(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node.parent
        var depth = 0
        while (current != null && depth < MAX_CLIMB) {
            val kind = current.className?.toString().orEmpty()
            if (kind.endsWith("ListView") || kind.endsWith("RecyclerView")) return true
            if (current.viewIdResourceName?.let { it in MODE_IDS } == true) return false
            current = current.parent
            depth++
        }
        return false
    }

    private fun textOf(node: AccessibilityNodeInfo): String {
        val parts = mutableListOf<String>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            n.text?.let { parts += it.toString() }
            n.contentDescription?.let { parts += it.toString() }
            if (depth < 3) for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(node, 0)
        return parts.joinToString(" ").lowercase()
    }

    private fun startButton(dialog: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        START_IDS.firstNotNullOfOrNull { id ->
            dialog.findAccessibilityNodeInfosByViewId(id).firstOrNull { it.isEnabled }
        }?.let { return it }
        return findByText(dialog)
    }

    private fun findByText(node: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > 30) return null
        val text = node.text?.toString()?.trim()?.lowercase()
        if (text != null && isStartText(text) && node.isEnabled) clickable(node)?.let { return it }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child -> findByText(child, depth + 1)?.let { return it } }
        }
        return null
    }

    internal fun isStartText(text: String): Boolean = text.trim().lowercase() in START_TEXT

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

    /** ACTION_CLICK, and a tap on its centre if Android ignores that. */
    private fun press(service: AccessibilityService, node: AccessibilityNodeInfo): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val bounds = Rect().also { node.getBoundsInScreen(it) }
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

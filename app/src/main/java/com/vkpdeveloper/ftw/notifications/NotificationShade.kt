package com.vkpdeveloper.ftw.notifications

import android.app.KeyguardManager
import android.content.Context
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * Whether the notification shade is pulled down, for "Show notifications
 * only in the shade". Android has no API for it, so the accessibility service
 * feeds this its window events.
 *
 * System UI announces the shade and quick settings as panes: one event when
 * each appears and one when it goes. Their titles differ between phone makers
 * ("Notification shade", "Notification drawer"), so any System UI pane counts.
 * Its other popups, such as the volume panel, are plain windows and don't.
 * Another app's window coming up also means the shade has closed, in case a
 * pane's going is missed.
 *
 * Main thread only: accessibility events and the notification listener both
 * arrive there.
 */
object NotificationShade {

    private const val SYSTEM_UI = "com.android.systemui"

    /** False while the accessibility service is off: then nothing can tell when the shade opens. */
    var watching = false
        private set

    var open = false
        private set

    /** Titles of the System UI panes showing now. */
    private val panes = mutableSetOf<String>()

    private val listeners = mutableSetOf<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    fun onServiceConnected() {
        watching = true
        panes.clear()
        open = false
        notifyListeners()
    }

    fun onServiceDisconnected() {
        watching = false
        panes.clear()
        open = false
        notifyListeners()
    }

    fun onScreenOff() {
        panes.clear()
        set(false)
    }

    /**
     * [keyboard] is the package of the keyboard in use: it can come up over
     * the shade's search or reply boxes, so it neither opens nor closes it.
     */
    fun onWindowEvent(context: Context, event: AccessibilityEvent, keyboard: String?) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val change = event.contentChangeTypes
        val appeared = change and AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED != 0
        val gone = change and AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED != 0
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            // Only pane titles: a window's own text can hold what notifications say.
            val title = if (appeared || gone) " title=${event.text}" else ""
            Log.d(TAG, "pkg=$pkg class=${event.className} change=$change$title")
        }
        if (pkg == keyboard) return
        if (pkg != SYSTEM_UI) {
            panes.clear()
            set(false)
            return
        }
        val title = event.text.joinToString(" ")
        when {
            appeared -> panes += title
            gone -> panes -= title
            else -> return
        }
        // The lock screen is System UI too; it never counts as the shade.
        val locked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        set(panes.isNotEmpty() && !locked)
    }

    private fun set(value: Boolean) {
        if (open == value) return
        open = value
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "open=$value")
        notifyListeners()
    }

    private fun notifyListeners() = listeners.toList().forEach { it() }

    /** Off unless turned on with `adb shell setprop log.tag.FtwShade DEBUG`. */
    private const val TAG = "FtwShade"
}

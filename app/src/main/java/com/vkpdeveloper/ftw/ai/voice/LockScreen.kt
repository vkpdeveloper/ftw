package com.vkpdeveloper.ftw.ai.voice

import android.app.KeyguardManager
import android.content.Context

/**
 * Asking before the phone is unlocked (N57, A30). Off by default: FTW asks to
 * unlock first. On: it answers, but only with tools that read or touch
 * nothing personal.
 */
object LockScreen {
    /** Safe with the phone in someone else's hand: nothing personal read back, nothing sent. */
    val TOOLS = setOf("control_media", "set_flashlight", "start_timer", "set_alarm")

    const val UNLOCK_FIRST = "Unlock your phone first."

    fun locked(context: Context) =
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    fun allowed(name: String) = name in TOOLS
}

package com.vkpdeveloper.ftw.link

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.WindowManager
import org.json.JSONObject

/**
 * `screen.wake`: a computer turns the phone's screen on and asks Android for
 * its unlock step, so face unlock can open the phone for someone sitting in
 * front of it. It never unlocks the phone itself and never types a PIN: on a
 * locked phone the person still unlocks it, by face or on the phone's own
 * PIN screen. Under the computer's Phone screen access ("screen.").
 *
 * The screen comes on from [WakeActivity], which shows over the lock screen
 * and turns the screen on. Android lets CalmOS open it from the background
 * because its accessibility service is on, as it does for the share prompt.
 */
object PhoneWake {
    const val REQUEST = "screen.wake"
    const val FEATURE = "screenWake"

    /** What the computer hears back: whether the screen was already on, and whether the phone is still locked. */
    fun wake(context: Context): JSONObject {
        val app = context.applicationContext
        val power = app.getSystemService(PowerManager::class.java)
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        val wasOn = power?.isInteractive ?: true
        val locked = keyguard?.isKeyguardLocked ?: false
        if (wasOn && !locked) return reply(wasOn = true, locked = false, asked = false)
        val intent = Intent(app, WakeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        val asked = runCatching { app.startActivity(intent) }.isSuccess
        if (!asked) throw LinkError.failed("The phone didn't let CalmOS turn its screen on. Turn on CalmOS in Accessibility on the phone.")
        return reply(wasOn, locked, asked = true)
    }

    internal fun reply(wasOn: Boolean, locked: Boolean, asked: Boolean): JSONObject =
        JSONObject().put("wasOn", wasOn).put("locked", locked).put("asked", asked)
}

/**
 * Shows for a moment over the lock screen to turn the screen on, then asks
 * Android to dismiss the lock screen. On a secure lock screen that only
 * brings up the phone's own unlock step (face unlock, or the PIN screen for
 * the person to use); it never gets past it. Closes itself once Android
 * answers, or after a few seconds.
 */
class WakeActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val giveUp = Runnable { finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        main.postDelayed(giveUp, GIVE_UP_MS)
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard == null || !keyguard.isKeyguardLocked) {
            main.postDelayed({ finish() }, SETTLE_MS)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            keyguard.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = finish()
                    override fun onDismissCancelled() = finish()
                    override fun onDismissError() = finish()
                },
            )
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
            main.postDelayed({ finish() }, SETTLE_MS)
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private companion object {
        /** Long enough for the screen to come on when the phone isn't locked. */
        const val SETTLE_MS = 1_500L
        /** The unlock step can sit open; this window doesn't wait on it. */
        const val GIVE_UP_MS = 30_000L
    }
}

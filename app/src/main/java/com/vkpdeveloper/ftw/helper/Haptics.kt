package com.vkpdeveloper.ftw.helper

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Single soft tick used for small confirmations (drawer selection,
 * onboarding page advance, demo reveals, sending a chat message).
 * EFFECT_TICK where available, a 10ms buzz otherwise.
 */
fun Context.hapticTick() = vibrate(firm = false)

/**
 * Firmer than [hapticTick]: for something the user waited on finishing (an AI
 * reply completing) rather than an acknowledgement of their own tap.
 */
fun Context.hapticConfirm() = vibrate(firm = true)

/**
 * Two quick taps: the app needs the user, rather than merely telling them
 * something happened. Reserved for moments that block on a decision.
 */
@Suppress("DEPRECATION")
fun Context.hapticAlert() {
    try {
        val vibrator = vibrator() ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(ALERT_PATTERN, -1))
        } else {
            vibrator.vibrate(ALERT_PATTERN, -1)
        }
    } catch (_: SecurityException) { }
}

@Suppress("DEPRECATION")
private fun Context.vibrate(firm: Boolean) {
    try {
        val vibrator = vibrator() ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val effect = if (firm) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK
            vibrator.vibrate(VibrationEffect.createPredefined(effect))
        } else {
            vibrator.vibrate(if (firm) 20L else 10L)
        }
    } catch (_: SecurityException) { }
}

@Suppress("DEPRECATION")
private fun Context.vibrator(): Vibrator? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

/** wait, buzz, gap, buzz. */
private val ALERT_PATTERN = longArrayOf(0L, 18L, 90L, 18L)

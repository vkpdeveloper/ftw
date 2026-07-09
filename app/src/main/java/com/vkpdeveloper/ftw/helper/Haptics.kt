package com.vkpdeveloper.ftw.helper

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Single soft tick used for small confirmations (drawer selection,
 * onboarding page advance, demo reveals). EFFECT_TICK where available,
 * a 10ms buzz otherwise.
 */
@Suppress("DEPRECATION")
fun Context.hapticTick() {
    try {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        } ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        } else {
            vibrator.vibrate(10L)
        }
    } catch (_: SecurityException) { }
}

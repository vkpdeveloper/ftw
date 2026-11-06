package com.vkpdeveloper.ftw.applock

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.config.AppLockConfig
import com.vkpdeveloper.ftw.data.Prefs
import java.io.File

/**
 * App lock's live state, wired to Prefs, the clock and the device's
 * biometrics. The rules themselves are in [AppLockGate].
 */
object AppLock {
    val sessions = AppLockSessions()

    /**
     * True while the accessibility service is connected. Only it can tell
     * when an app was left, so without it there is no grace: every open asks.
     */
    @Volatile
    var tracking = false

    fun now(): Long = SystemClock.elapsedRealtime()

    /**
     * Debug builds only: an empty `files/app_lock_short_grace` file shortens
     * the grace to 30 seconds for testing.
     * `adb shell run-as com.vkpdeveloper.ftw.debug touch files/app_lock_short_grace`
     */
    fun graceMillis(context: Context): Long =
        if (BuildConfig.DEBUG && File(context.filesDir, "app_lock_short_grace").exists()) 30_000L
        else AppLockGate.GRACE_MILLIS

    /**
     * Debug builds only: an empty `files/app_lock_recordable` file drops
     * FLAG_SECURE from the lock screen so screen recordings can show it.
     * Release builds always keep it.
     */
    fun recordable(context: Context): Boolean =
        BuildConfig.DEBUG && File(context.filesDir, "app_lock_recordable").exists()

    /** Whether opening [packageName] right now has to go through the lock screen first. */
    fun needsUnlock(context: Context, packageName: String): Boolean {
        val prefs = Prefs(context)
        val locked = prefs.appLockPackages
        // Cheap exit: nearly every window change is an app that isn't locked.
        if (!prefs.appLockEnabled || packageName !in locked) return false
        val open = tracking && sessions.isOpen(packageName, now(), graceMillis(context))
        return AppLockGate.needsUnlock(packageName, enabled = true, locked, alwaysOpen(context), open) &&
            // With no fingerprint or screen lock there is nothing to check
            // against, so nothing can be locked.
            canAuthenticate(context)
    }

    fun alwaysOpen(context: Context): Set<String> =
        AppLockGate.ALWAYS_OPEN + listOfNotNull(context.packageName, defaultDialer(context), settingsPackage(context))

    /** Fingerprint, or the device PIN, pattern or password as the fallback. */
    val authenticators: Int
        // BIOMETRIC_STRONG with DEVICE_CREDENTIAL isn't supported on Android 9 and 10.
        get() = if (Build.VERSION.SDK_INT in Build.VERSION_CODES.P..Build.VERSION_CODES.Q) {
            BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        } else {
            BIOMETRIC_STRONG or DEVICE_CREDENTIAL
        }

    fun promptInfo(title: String): BiometricPrompt.PromptInfo = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setAllowedAuthenticators(authenticators)
        .setConfirmationRequired(false)
        .build()

    /**
     * Asks for the fingerprint or screen lock, then runs [onSuccess].
     * Cancelling or failing runs [onCancel] instead, so what it guards stays
     * as it was.
     */
    fun confirm(activity: FragmentActivity, title: String, onCancel: () -> Unit = {}, onSuccess: () -> Unit) {
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onCancel()
        }
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback).authenticate(promptInfo(title))
    }

    /** Applies App lock settings a load held back, once the owner confirmed them. config.json follows through the mirror. */
    fun apply(context: Context, settings: AppLockConfig) {
        val prefs = Prefs(context)
        prefs.appLockEnabled = settings.enabled
        prefs.appLockPackages = settings.packages.toSet()
    }

    fun canAuthenticate(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS

    fun hasFingerprint(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    private fun defaultDialer(context: Context): String? = runCatching {
        context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
    }.getOrNull()

    private fun settingsPackage(context: Context): String? = runCatching {
        context.packageManager
            .resolveActivity(Intent(Settings.ACTION_SETTINGS), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
    }.getOrNull()
}

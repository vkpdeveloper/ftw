package com.vkpdeveloper.ftw.applock

import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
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
import com.vkpdeveloper.ftw.helper.showToast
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
        // Cheap exit: nearly every window change is an app that isn't locked.
        // The enabled flag is one read; the package set is a copy.
        if (!prefs.appLockEnabled) return false
        val locked = prefs.appLockPackages
        if (packageName !in locked) return false
        val open = tracking && sessions.isOpen(packageName, now(), graceMillis(context))
        return AppLockGate.needsUnlock(packageName, enabled = true, locked, alwaysOpen(context), open) &&
            // With no screen lock there is nothing to check against, so
            // nothing can be locked.
            hasScreenLock(context)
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

    /**
     * [confirmationRequired] makes a passive match (face) wait for a tap, so
     * a settings change is never confirmed just by looking at the phone.
     */
    fun promptInfo(title: String, confirmationRequired: Boolean = false): BiometricPrompt.PromptInfo =
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setAllowedAuthenticators(authenticators)
            .setConfirmationRequired(confirmationRequired)
            .build()

    /** Prompt title for App lock changes a config.json load or a restore brought in. */
    const val APPLY_LOADED = "Apply App lock changes"

    /**
     * The gate every App lock settings change goes through, prompting over
     * [context]'s activity. [onNoScreenLock] runs when there is nothing to
     * check against; Settings shows a sheet there, everything else a toast.
     */
    fun changes(
        context: Context,
        onNoScreenLock: () -> Unit = { context.showToast(AppLockChanges.NEEDS_SCREEN_LOCK) },
    ): AppLockChanges = AppLockChanges(
        hasScreenLock = { hasScreenLock(context) },
        authenticate = { title, onResult -> prompt(context, title, onResult) },
        onNoScreenLock = onNoScreenLock,
    )

    /** Android's screen lock picker, or its security page where the picker can't open directly. */
    fun openScreenLockSettings(context: Context) {
        val picker = Intent(DevicePolicyManager.ACTION_SET_NEW_PASSWORD).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val security = Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(picker)
        } catch (_: ActivityNotFoundException) {
            context.startActivity(security)
        }
    }

    private fun prompt(context: Context, title: String, onResult: (Boolean) -> Unit) {
        val activity = context as? FragmentActivity ?: return onResult(false)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onResult(true)

            // Cancelled, timed out, locked out, or the screen turned off.
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onResult(false)

            // onAuthenticationFailed (a finger that didn't match) is left
            // alone: the prompt stays up for another try.
        }
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback)
            .authenticate(promptInfo(title, confirmationRequired = true))
    }

    /** Applies App lock settings a load held back, once the owner confirmed them. config.json follows through the mirror. */
    fun apply(context: Context, settings: AppLockConfig) {
        val prefs = Prefs(context)
        prefs.appLockEnabled = settings.enabled
        prefs.appLockPackages = settings.packages.toSet()
    }

    /**
     * A PIN, pattern or password is set. A fingerprint needs one too, so this
     * is whether there is anything to check against. Asked of the keyguard,
     * not BiometricManager, whose answer also depends on the sensor's state
     * and the phone maker's build. App lock must never read a sensor problem
     * as "no lock" and let changes or locked apps through.
     */
    fun hasScreenLock(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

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

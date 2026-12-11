package com.vkpdeveloper.ftw.onboarding

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.appUsagePermissionGranted
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.helper.isDefaultLauncher
import com.vkpdeveloper.ftw.storage.FtwRoot

/**
 * Single source of truth for "is this capability turned on?" checks and
 * the corresponding intent that walks the user to the right system page.
 *
 * Used by:
 *  - [SetupPage] to render row states.
 *  - The Settings → System → Setup hub to render row states.
 *  - Just-in-time rationale dialogs at feature entry points.
 *
 * Each capability is keyed by [Capability] enum entries; the same key is
 * used by [Prefs.permissionAskedAt] for throttling JIT prompts.
 */
object PermissionStatus {

    enum class Capability(val key: String) {
        DEFAULT_LAUNCHER("default_launcher"),
        FINANCE_FOLDER("finance_folder"),
        SMS("sms"),
        OVERLAY("overlay"),
        NOTIFICATION_LISTENER("notification_listener"),
        BATTERY_OPTIMIZATION("battery_optimization"),
        CONTACTS("contacts"),
        CALL_PHONE("call_phone"),
        USAGE_STATS("usage_stats"),
        ACCESSIBILITY("accessibility"),
        POST_NOTIFICATIONS("post_notifications"),
        DND_ACCESS("dnd_access"),
        CALENDAR("calendar"),
        MICROPHONE("microphone"),
        /** Computers: see, answer and decline calls. */
        PHONE_CALLS("phone_calls"),
        /** Computers: recent photos. Android 14+ can limit it to chosen photos. */
        PHOTOS("photos"),
        /** Computers: phone files. All files access on Android 11+, the storage permissions before. Full build only. */
        PHONE_FILES("phone_files"),
        /** Computers: read and send text messages. Full build only. */
        TEXTS("texts"),
        /** Computers: call history. Full build only. */
        CALL_LOG("call_log"),
    }

    fun isGranted(context: Context, prefs: Prefs, capability: Capability): Boolean = when (capability) {
        Capability.DEFAULT_LAUNCHER -> context.isDefaultLauncher()
        Capability.FINANCE_FOLDER -> FtwRoot.isCustom(context)
        Capability.SMS -> isSmsGranted(context)
        Capability.OVERLAY -> isOverlayGranted(context)
        Capability.NOTIFICATION_LISTENER -> isNotificationListenerEnabled(context)
        Capability.BATTERY_OPTIMIZATION -> isBatteryOptimizationOff(context)
        Capability.CONTACTS -> isPermissionGranted(context, Manifest.permission.READ_CONTACTS)
        Capability.CALL_PHONE -> isPermissionGranted(context, Manifest.permission.CALL_PHONE)
        Capability.USAGE_STATS -> isUsageStatsGranted(context)
        Capability.ACCESSIBILITY -> isAccessServiceEnabled(context)
        Capability.POST_NOTIFICATIONS ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                isPermissionGranted(context, Manifest.permission.POST_NOTIFICATIONS)
            else true
        Capability.DND_ACCESS -> isDndAccessGranted(context)
        Capability.CALENDAR -> isPermissionGranted(context, Manifest.permission.READ_CALENDAR)
        Capability.MICROPHONE -> isPermissionGranted(context, Manifest.permission.RECORD_AUDIO)
        // Dialing (CALL_PHONE) is asked for with the rest, but only the ringing side gates
        // Calls, so people who turned Calls on before dialing existed keep it.
        Capability.PHONE_CALLS -> runtimePermissions(capability)
            .filter { it != Manifest.permission.CALL_PHONE }
            .all { isPermissionGranted(context, it) }
        Capability.PHOTOS -> isPhotosGranted(context)
        Capability.PHONE_FILES -> com.vkpdeveloper.ftw.link.LinkPhoneFiles.granted(context)
        Capability.TEXTS -> com.vkpdeveloper.ftw.link.phone.SmsStore.granted(context)
        Capability.CALL_LOG -> com.vkpdeveloper.ftw.link.phone.CallsStore.granted(context)
    }

    fun isPhotosGranted(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
            isPermissionGranted(context, Manifest.permission.READ_MEDIA_IMAGES) ||
                isPermissionGranted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
            isPermissionGranted(context, Manifest.permission.READ_MEDIA_IMAGES)
        else -> isPermissionGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /**
     * Videos ride on the Photos switch. Partial access on 14+ covers the
     * videos the person picked, but Android keeps that grant next to full
     * photo access too, so it only counts while photos are partial as well.
     */
    fun isVideosGranted(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
            isPermissionGranted(context, Manifest.permission.READ_MEDIA_VIDEO) ||
                (isPermissionGranted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) &&
                    !isPermissionGranted(context, Manifest.permission.READ_MEDIA_IMAGES))
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
            isPermissionGranted(context, Manifest.permission.READ_MEDIA_VIDEO)
        else -> isPermissionGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun isDndAccessGranted(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted

    fun isSmsGranted(context: Context): Boolean =
        isPermissionGranted(context, Manifest.permission.RECEIVE_SMS) &&
            isPermissionGranted(context, Manifest.permission.READ_SMS)

    fun isOverlayGranted(context: Context): Boolean =
        Settings.canDrawOverlays(context)

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver, "enabled_notification_listeners"
        )
        return enabled?.contains(context.packageName, ignoreCase = true) == true
    }

    fun isBatteryOptimizationOff(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isUsageStatsGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return runCatching { context.appUsagePermissionGranted() }.getOrDefault(false)
    }

    private fun isPermissionGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Builds the Intent to walk the user to the right system page for a
     * capability that the OS only grants via Settings (not a runtime
     * dialog). Returns null for capabilities granted via the runtime
     * permission dialog — the caller should request those directly.
     */
    fun systemSettingsIntent(context: Context, capability: Capability): Intent? = when (capability) {
        Capability.OVERLAY ->
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
        Capability.NOTIFICATION_LISTENER ->
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        Capability.BATTERY_OPTIMIZATION ->
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${context.packageName}"))
        Capability.USAGE_STATS ->
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        Capability.ACCESSIBILITY ->
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        Capability.DND_ACCESS ->
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        Capability.PHONE_FILES -> com.vkpdeveloper.ftw.link.LinkPhoneFiles.grantIntent(context)
        Capability.DEFAULT_LAUNCHER, Capability.FINANCE_FOLDER,
        Capability.SMS, Capability.CONTACTS, Capability.CALL_PHONE,
        Capability.POST_NOTIFICATIONS, Capability.CALENDAR, Capability.MICROPHONE,
        Capability.PHONE_CALLS, Capability.PHOTOS, Capability.TEXTS, Capability.CALL_LOG -> null
    }

    /**
     * For capabilities granted via runtime permission dialog, returns the
     * permission strings to pass to RequestMultiplePermissions. Returns
     * empty for non-runtime capabilities.
     */
    fun runtimePermissions(capability: Capability): Array<String> = when (capability) {
        Capability.SMS -> arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
        Capability.CONTACTS -> arrayOf(Manifest.permission.READ_CONTACTS)
        Capability.CALL_PHONE -> arrayOf(Manifest.permission.CALL_PHONE)
        Capability.CALENDAR -> arrayOf(Manifest.permission.READ_CALENDAR)
        Capability.MICROPHONE -> arrayOf(Manifest.permission.RECORD_AUDIO)
        Capability.PHONE_CALLS ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.CALL_PHONE)
            else arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE)
        Capability.PHOTOS -> when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        Capability.POST_NOTIFICATIONS ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                arrayOf(Manifest.permission.POST_NOTIFICATIONS)
            else emptyArray()
        // Android 11+ grants all files access on its own settings page instead.
        Capability.PHONE_FILES ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) com.vkpdeveloper.ftw.link.phone.FilesStore.legacyPermissions
            else emptyArray()
        Capability.TEXTS -> com.vkpdeveloper.ftw.link.phone.SmsStore.permissions
        Capability.CALL_LOG -> com.vkpdeveloper.ftw.link.phone.CallsStore.permissions
        else -> emptyArray()
    }

    /**
     * Build the role-manager intent for ROLE_HOME. Returns null on
     * pre-Q where the role manager is unavailable (caller should fall
     * back to ACTION_HOME_SETTINGS).
     */
    fun homeRoleIntent(activity: Activity): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val rm = activity.getSystemService(Context.ROLE_SERVICE) as? RoleManager ?: return null
        if (!rm.isRoleAvailable(RoleManager.ROLE_HOME)) return null
        return rm.createRequestRoleIntent(RoleManager.ROLE_HOME)
    }
}

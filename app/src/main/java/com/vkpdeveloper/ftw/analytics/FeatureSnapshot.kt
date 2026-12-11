package com.vkpdeveloper.ftw.analytics

import android.content.Context
import android.os.Build
import com.vkpdeveloper.ftw.assistant.PhoneAssistant
import com.vkpdeveloper.ftw.config.AppearanceConfig
import com.vkpdeveloper.ftw.config.GesturesConfig
import com.vkpdeveloper.ftw.config.HomeConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.SubscriptionStore
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.link.LinkPeers
import com.vkpdeveloper.ftw.links.LinkController
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.profiles.ProfileStore

/**
 * The `features_snapshot` properties: which features are on, as booleans,
 * enum ids and counts. Never names, packages, amounts or text. Screen time is
 * left out on purpose: the usage access prompt promises no app usage data is
 * collected.
 */
internal object FeatureSnapshot {

    /** Every key [collect] may send, so [Analytics] lets them through. */
    val KEYS: Set<String> = setOf(
        "ai_mode", "chat_on", "assistant_model", "assistant_role", "default_launcher",
        "deep_mode_active", "habits", "habits_on_home", "spends_budget_set", "subscriptions",
        "app_lock", "app_lock_apps", "otp_codes", "offers_filter", "dnd_hide", "now_playing",
        "profiles", "links", "aliases", "paused_apps", "home_content", "home_apps", "font", "ink",
        "theme", "text_size", "screen_time_on", "dock_mode", "status_bar", "swipe_down",
        "drawer_shortcuts", "glance_battery", "glance_spend", "glance_alarm", "glance_steps",
        "daily_tip", "hide_amounts", "double_tap_lock", "backup_daily", "custom_folder",
        "companion_on", "paired_computers", "companion_notifications", "companion_calls",
        "companion_photos", "companion_phone_files", "companion_screen_time", "companion_camera",
        "companion_texts", "companion_call_log",
    ) + PermissionStatus.Capability.entries.map { "granted_${it.key}" }

    fun collect(context: Context): Map<String, Any> {
        val prefs = Prefs(context)
        val granted = PermissionStatus.Capability.entries.associate {
            "granted_${it.key}" to runCatching { PermissionStatus.isGranted(context, prefs, it) }.getOrDefault(false)
        }
        val doubleTapLock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessServiceEnabled(context) else prefs.lockModeOn
        return mapOf(
            "ai_mode" to prefs.aiMode.id,
            "chat_on" to prefs.chatGptEnabled,
            "assistant_model" to prefs.assistantModel,
            "assistant_role" to PhoneAssistant.isFtw(context),
            "default_launcher" to granted.getValue("granted_${PermissionStatus.Capability.DEFAULT_LAUNCHER.key}"),
            "deep_mode_active" to prefs.deepModeActive,
            "habits" to HabitsRegistry.snapshot().count { it.enabled },
            "habits_on_home" to (prefs.homeContent == com.vkpdeveloper.ftw.data.Constants.HomeContent.HABITS),
            "spends_budget_set" to (prefs.budgetIncome > 0.0),
            "subscriptions" to runCatching { SubscriptionStore.read(context).size }.getOrDefault(0),
            "app_lock" to prefs.appLockEnabled,
            "app_lock_apps" to prefs.appLockPackages.size,
            "otp_codes" to prefs.glanceShowCodes,
            "offers_filter" to prefs.offersFilterEnabled,
            "dnd_hide" to prefs.hideNotificationsDuringDnd,
            "only_in_shade" to prefs.notificationsOnlyInShade,
            "now_playing" to prefs.nowPlayingEnabled,
            "profiles" to runCatching { ProfileStore.snapshot(context).profiles.size }.getOrDefault(1),
            "links" to LinkController.parse(prefs.savedLinksJson).size,
            "aliases" to AppAliasController.parse(prefs.appAliasesJson).size,
            "paused_apps" to PausedAppsStore(context).packages.size,
            "home_content" to HomeConfig.homeContentToString(prefs.homeContent),
            "home_apps" to prefs.homeAppsNum,
            "font" to prefs.appFont,
            "ink" to prefs.appInk,
            "theme" to AppearanceConfig.themeToString(prefs.appTheme),
            "text_size" to prefs.textSizeScale,
            "screen_time_on" to prefs.screenTimeEnabled,
            "dock_mode" to prefs.dockModeEnabled,
            "status_bar" to prefs.showStatusBar,
            "swipe_down" to GesturesConfig.swipeDownActionToString(prefs.swipeDownAction),
            "drawer_shortcuts" to prefs.drawerShortcutsEnabled,
            "glance_battery" to prefs.glanceShowBattery,
            "glance_spend" to prefs.glanceShowSpend,
            "glance_alarm" to prefs.glanceShowAlarm,
            "glance_steps" to prefs.glanceShowSteps,
            "daily_tip" to prefs.tipsEnabled,
            "hide_amounts" to prefs.privacyMode,
            "double_tap_lock" to doubleTapLock,
            "backup_daily" to (prefs.backupDailyEnabled && prefs.driveAccountEmail.isNotBlank()),
            "custom_folder" to granted.getValue("granted_${PermissionStatus.Capability.FINANCE_FOLDER.key}"),
            "companion_on" to prefs.companionEnabled,
            "paired_computers" to LinkPeers.also { it.ensureLoaded(context) }.peers.value.size,
            "companion_notifications" to prefs.companionNotifications,
            "companion_calls" to prefs.companionCalls,
            "companion_photos" to prefs.companionPhotos,
            "companion_phone_files" to prefs.companionFiles,
            "companion_screen_time" to prefs.companionScreenTime,
            "companion_camera" to prefs.companionCamera,
            "companion_texts" to prefs.companionTexts,
            "companion_call_log" to prefs.companionCallLog,
        ) + granted
    }
}

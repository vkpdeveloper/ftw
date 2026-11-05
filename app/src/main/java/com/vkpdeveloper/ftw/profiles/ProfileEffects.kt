package com.vkpdeveloper.ftw.profiles

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.LauncherApps
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.service.notification.Condition
import android.service.notification.ZenDeviceEffects
import android.service.notification.ZenPolicy
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import org.json.JSONObject

/**
 * What a profile changes outside FTW: Do Not Disturb, the ringer, grayscale
 * and work apps. Each effect remembers the phone's own setting the first time
 * a profile changes it and puts it back once a profile that leaves it alone
 * is on, so switching never loses the user's setting.
 *
 * On Android 10+ Do Not Disturb and grayscale use one Android "mode" (an
 * automatic rule) per profile, so who gets through is the profile's own and
 * the user's Do Not Disturb settings are never rewritten. Older phones turn
 * on priority-only mode instead and choosing who gets through is hidden.
 */
object ProfileEffects {

    /** Grayscale needs Android 15's device effects. */
    const val GRAYSCALE_SDK = Build.VERSION_CODES.VANILLA_ICE_CREAM
    /** Per-profile who-gets-through needs Android 10's automatic rule state. */
    const val ZEN_RULE_SDK = Build.VERSION_CODES.Q
    const val WORK_APPS_SDK = Build.VERSION_CODES.P

    private const val RINGER_BEFORE = "ringer_before"
    private const val FILTER_BEFORE = "filter_before"
    private const val WORK_BEFORE = "work_before"
    private const val ZEN_RULES = "zen_rules"

    fun hasPolicyAccess(context: Context): Boolean = notifications(context).isNotificationPolicyAccessGranted

    fun hasWorkProfile(context: Context): Boolean =
        Build.VERSION.SDK_INT >= WORK_APPS_SDK && workUser(context) != null

    /** Called after every switch, and after the active profile's options change. */
    fun apply(context: Context, from: Profile, to: Profile) {
        runCatching { applyDnd(context, from, to) }
        runCatching { applyRinger(context, to) }
        runCatching { applyWorkApps(context, to) }
    }

    /** Drops what Android keeps for a deleted profile. */
    fun forget(context: Context, profileId: String) {
        if (Build.VERSION.SDK_INT < ZEN_RULE_SDK) return
        val ids = zenRules(context)
        val ruleId = ids.remove(profileId) ?: return
        runCatching { notifications(context).removeAutomaticZenRule(ruleId) }
        saveZenRules(context, ids)
    }

    // ── Do Not Disturb and grayscale ─────────────────────────────────────────

    private fun applyDnd(context: Context, from: Profile, to: Profile) {
        val nm = notifications(context)
        if (!nm.isNotificationPolicyAccessGranted) return
        if (Build.VERSION.SDK_INT >= ZEN_RULE_SDK) {
            if (from.id != to.id) setRule(context, from, on = false)
            setRule(context, to, on = to.dnd != null || (to.grayscale && Build.VERSION.SDK_INT >= GRAYSCALE_SDK))
            return
        }
        // Android 7 to 9: one global switch. Save the user's own filter the first time.
        val state = state(context)
        if (to.dnd != null) {
            if (!state.contains(FILTER_BEFORE)) state.edit { putInt(FILTER_BEFORE, nm.currentInterruptionFilter) }
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        } else if (state.contains(FILTER_BEFORE)) {
            nm.setInterruptionFilter(state.getInt(FILTER_BEFORE, NotificationManager.INTERRUPTION_FILTER_ALL))
            state.edit { remove(FILTER_BEFORE) }
        }
    }

    @RequiresApi(ZEN_RULE_SDK)
    private fun setRule(context: Context, profile: Profile, on: Boolean) {
        val nm = notifications(context)
        val ids = zenRules(context)
        val existing = ids[profile.id]?.let { id -> nm.getAutomaticZenRule(id)?.let { id to it } }
        if (!on && existing == null) return
        val rule = buildRule(context, profile)
        val ruleId = if (existing != null) {
            nm.updateAutomaticZenRule(existing.first, rule)
            existing.first
        } else {
            nm.addAutomaticZenRule(rule).also { ids[profile.id] = it; saveZenRules(context, ids) }
        }
        val state = if (on) Condition.STATE_TRUE else Condition.STATE_FALSE
        nm.setAutomaticZenRuleState(ruleId, Condition(conditionId(context, profile), profile.name, state))
    }

    @RequiresApi(ZEN_RULE_SDK)
    private fun buildRule(context: Context, profile: Profile): AutomaticZenRule {
        val dnd = profile.dnd
        val filter = if (dnd != null) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
        val owner = ComponentName(context, ProfileTrampolineActivity::class.java)
        val policy = dnd?.let(::zenPolicy)
        if (Build.VERSION.SDK_INT >= GRAYSCALE_SDK) {
            return AutomaticZenRule.Builder(profile.name, conditionId(context, profile))
                .setConfigurationActivity(owner)
                .setInterruptionFilter(filter)
                .setZenPolicy(policy)
                .setDeviceEffects(ZenDeviceEffects.Builder().setShouldDisplayGrayscale(profile.grayscale).build())
                .setManualInvocationAllowed(false)
                .build()
        }
        return AutomaticZenRule(profile.name, null, owner, conditionId(context, profile), policy, filter, true)
    }

    @RequiresApi(ZEN_RULE_SDK)
    private fun zenPolicy(dnd: Dnd): ZenPolicy {
        val people = when (dnd.calls) {
            "anyone" -> ZenPolicy.PEOPLE_TYPE_ANYONE
            "contacts" -> ZenPolicy.PEOPLE_TYPE_CONTACTS
            "none" -> ZenPolicy.PEOPLE_TYPE_NONE
            else -> ZenPolicy.PEOPLE_TYPE_STARRED
        }
        return ZenPolicy.Builder()
            .allowCalls(people)
            .allowMessages(people)
            .allowRepeatCallers(dnd.repeatCallers)
            .allowAlarms(true)
            .allowMedia(true)
            .build()
    }

    private fun conditionId(context: Context, profile: Profile): Uri =
        Uri.parse("condition://${context.packageName}/profile/${profile.id}")

    // ── ringer ───────────────────────────────────────────────────────────────

    private fun applyRinger(context: Context, to: Profile) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        // Silent needs Do Not Disturb access since Android 7.
        if (!notifications(context).isNotificationPolicyAccessGranted) return
        val state = state(context)
        val wanted = when (to.ringer) {
            "ring" -> AudioManager.RINGER_MODE_NORMAL
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            "silent" -> AudioManager.RINGER_MODE_SILENT
            else -> null
        }
        if (wanted != null) {
            if (!state.contains(RINGER_BEFORE)) state.edit { putInt(RINGER_BEFORE, audio.ringerMode) }
            audio.ringerMode = wanted
        } else if (state.contains(RINGER_BEFORE)) {
            audio.ringerMode = state.getInt(RINGER_BEFORE, AudioManager.RINGER_MODE_NORMAL)
            state.edit { remove(RINGER_BEFORE) }
        }
    }

    // ── work apps ────────────────────────────────────────────────────────────

    private fun applyWorkApps(context: Context, to: Profile) {
        if (Build.VERSION.SDK_INT < WORK_APPS_SDK) return
        val user = workUser(context) ?: return
        val users = context.getSystemService(Context.USER_SERVICE) as UserManager
        val state = state(context)
        val on = to.workApps
        if (on != null) {
            if (!state.contains(WORK_BEFORE)) state.edit { putBoolean(WORK_BEFORE, !users.isQuietModeEnabled(user)) }
            users.requestQuietModeEnabled(!on, user)
        } else if (state.contains(WORK_BEFORE)) {
            users.requestQuietModeEnabled(!state.getBoolean(WORK_BEFORE, true), user)
            state.edit { remove(WORK_BEFORE) }
        }
    }

    private fun workUser(context: Context): android.os.UserHandle? {
        val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        val me = android.os.Process.myUserHandle()
        return launcher.profiles.firstOrNull { it != me }
    }

    // ── storage ──────────────────────────────────────────────────────────────

    private fun zenRules(context: Context): MutableMap<String, String> {
        val json = runCatching { JSONObject(state(context).getString(ZEN_RULES, "{}")!!) }.getOrDefault(JSONObject())
        return json.keys().asSequence().associateWith { json.getString(it) }.toMutableMap()
    }

    private fun saveZenRules(context: Context, ids: Map<String, String>) {
        state(context).edit { putString(ZEN_RULES, JSONObject(ids).toString()) }
    }

    private fun notifications(context: Context): NotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun state(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("profile_effects", Context.MODE_PRIVATE)
}

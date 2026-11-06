package com.vkpdeveloper.ftw.chatgpt

import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import org.json.JSONObject

/**
 * A tool that failed only because FTW lacks an access the user can grant
 * (C04). The chat offers "Turn on" under the step and, once granted, runs
 * the same round again.
 */
data class BlockedCapabilityUi(
    val capability: Capability,
    /** "Usage access": what the row says is needed. */
    val label: String,
    /** One plain sentence for the ask sheet. */
    val why: String,
)

internal object BlockedCapabilities {
    /**
     * The access a failed tool output says is missing, or null. Kept to codes
     * a single system switch fixes; anything else stays a plain failure.
     */
    fun from(arguments: String, output: String): BlockedCapabilityUi? {
        val result = runCatching { JSONObject(output) }.getOrNull() ?: return null
        if (result.optBoolean("ok", true)) return null
        val code = result.optJSONObject("error")?.optString("code") ?: return null
        return when (code) {
            "usage_access_missing" -> BlockedCapabilityUi(
                Capability.USAGE_STATS, "Usage access", "So your bot can read screen time and app use.",
            )
            "deep_mode_unavailable" -> dnd()
            "contacts_permission_missing" -> BlockedCapabilityUi(
                Capability.CONTACTS, "Contacts access", "So your bot can find the person you mean.",
            )
            "command_unavailable" -> when (runCatching { JSONObject(arguments).optString("command") }.getOrNull()) {
                SystemCommandHelper.ID_DND_ON, SystemCommandHelper.ID_DND_OFF -> dnd()
                in ACCESSIBILITY_COMMANDS -> BlockedCapabilityUi(
                    Capability.ACCESSIBILITY, "Accessibility access", "So your bot can run this phone command for you.",
                )
                else -> null
            }
            else -> null
        }
    }

    private val ACCESSIBILITY_COMMANDS = setOf(
        SystemCommandHelper.ID_LOCK,
        SystemCommandHelper.ID_SCREENSHOT,
        SystemCommandHelper.ID_NOTIFICATIONS,
        SystemCommandHelper.ID_QUICK_SETTINGS,
        SystemCommandHelper.ID_RECENTS,
        SystemCommandHelper.ID_POWER,
    )

    private fun dnd() = BlockedCapabilityUi(
        Capability.DND_ACCESS, "Do Not Disturb access", "So your bot can turn Do Not Disturb on and off.",
    )
}

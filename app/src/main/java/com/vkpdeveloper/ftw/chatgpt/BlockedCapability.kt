package com.vkpdeveloper.ftw.chatgpt

import com.vkpdeveloper.ftw.actions.ActionTools
import com.vkpdeveloper.ftw.actions.ScreenPullTool
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import org.json.JSONObject

/**
 * A tool that failed only because ftw lacks an access the user can grant
 * (C04). Chats and the assistant offer "Turn on" in place and, once granted,
 * run the same request again.
 */
data class BlockedCapabilityUi(
    val capability: Capability,
    /** "Contacts access": what the row says is needed. */
    val label: String,
    /** One plain sentence for the ask sheet. */
    val why: String,
)

internal object BlockedCapabilities {
    /**
     * The access a tool output says is missing, or null. Kept to codes one
     * system switch fixes; anything else stays a plain failure. A question can
     * need one too ([NEEDS]): it already offers a way on without it.
     */
    fun from(output: JSONObject, arguments: JSONObject? = null): BlockedCapabilityUi? {
        val code =
            if (output.optBoolean("ok", true)) output.optJSONObject("data")?.optString(NEEDS)
            else output.optJSONObject("error")?.optString("code")
        return when (code) {
            CALL_PERMISSION ->
                BlockedCapabilityUi(Capability.CALL_PHONE, "Phone access", "So I can call people for you.")
            ActionTools.CONTACTS_PERMISSION, "contacts_permission_missing" ->
                BlockedCapabilityUi(Capability.CONTACTS, "Contacts access", "So I can find the person you mean.")
            "usage_access_missing" ->
                BlockedCapabilityUi(Capability.USAGE_STATS, "Usage access", "So I can read screen time and app use.")
            "media_permission" ->
                BlockedCapabilityUi(Capability.NOTIFICATION_LISTENER, "Notification access", "So I can control what's playing.")
            ScreenPullTool.OVERLAY_PERMISSION ->
                BlockedCapabilityUi(Capability.OVERLAY, "Show over other apps", "So the spend card can open over this app.")
            ScreenPullTool.SPEND_NOT_SET_UP ->
                BlockedCapabilityUi(Capability.FINANCE_FOLDER, "A folder for spending", "So spends have somewhere to be saved.")
            ActionTools.NOT_HOME_APP ->
                BlockedCapabilityUi(Capability.DEFAULT_LAUNCHER, "CalmOS as home app", "Only the home app can open app shortcuts.")
            "deep_mode_unavailable", DND_PERMISSION -> dnd()
            "command_unavailable" -> when (arguments?.optString("command")) {
                SystemCommandHelper.ID_DND_ON, SystemCommandHelper.ID_DND_OFF -> dnd()
                in ACCESSIBILITY_COMMANDS ->
                    BlockedCapabilityUi(Capability.ACCESSIBILITY, "Accessibility access", "So I can run this phone command.")
                else -> null
            }
            else -> null
        }
    }

    /** In the data of a question: the code of the access that would make it do more. */
    const val NEEDS = "needs"
    const val CALL_PERMISSION = "call_permission"
    const val DND_PERMISSION = "dnd_permission"

    fun from(output: String, arguments: String): BlockedCapabilityUi? {
        val result = runCatching { JSONObject(output) }.getOrNull() ?: return null
        return from(result, runCatching { JSONObject(arguments) }.getOrNull())
    }

    private val ACCESSIBILITY_COMMANDS = setOf(
        SystemCommandHelper.ID_LOCK,
        SystemCommandHelper.ID_SCREENSHOT,
        SystemCommandHelper.ID_NOTIFICATIONS,
        SystemCommandHelper.ID_QUICK_SETTINGS,
        SystemCommandHelper.ID_RECENTS,
        SystemCommandHelper.ID_POWER,
    )

    private fun dnd() =
        BlockedCapabilityUi(Capability.DND_ACCESS, "Do Not Disturb access", "So I can turn Do Not Disturb on and off.")
}

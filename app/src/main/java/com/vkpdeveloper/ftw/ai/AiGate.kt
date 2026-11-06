package com.vkpdeveloper.ftw.ai

import android.content.Context
import com.vkpdeveloper.ftw.assistant.AssistantOverlayService
import com.vkpdeveloper.ftw.data.Prefs

/** The part of FTW asking for AI. Usage and Activity group by it. */
enum class AiSurface(val label: String, val tier: AiTier) {
    CHAT("Chat", AiTier.THINKING),
    ASSISTANT("Assistant", AiTier.QUICK),
    DRAWER("Search", AiTier.QUICK),
    HOME("Home", AiTier.QUICK),
    TASKS("Tasks", AiTier.QUICK),
    NOTIFICATIONS("Notifications", AiTier.QUICK),
    SELECTED_TEXT("Selected text", AiTier.QUICK),
    SCREEN("This screen", AiTier.QUICK),
    CAPTURE("Capture", AiTier.QUICK),
    SHARE("Shared to FTW", AiTier.QUICK),
    SETUP("Setup", AiTier.THINKING),
    BACKGROUND("Background", AiTier.QUICK),
}

/** Why AI can't run right now, with the one line a surface shows for it. */
enum class AiBlock(val message: String) {
    OFF("AI is off."),
    PHONE_ONLY("AI is set to this phone only."),
    DAILY_LIMIT("Daily AI limit reached."),
    NO_MODEL("Set up AI in Settings first."),
}

class AiBlockedException(val block: AiBlock) : IllegalStateException(block.message)

/**
 * The one check every AI entry point makes before showing itself or calling a
 * model. With AI [AiMode.OFF] nothing AI shows anywhere: no rows, lines,
 * gestures or settings beyond the switch itself.
 *
 * - UI: hide AI rows unless [isOn]; hide rows that need data unless [allows].
 * - Requests: go through [AiClient], which calls [block] and throws
 *   [AiBlockedException] instead of sending.
 */
object AiGate {
    fun mode(context: Context): AiMode = AiSettings(context).mode

    fun isOn(context: Context): Boolean = mode(context) != AiMode.OFF

    /** Cloud providers are allowed only with AI fully on. */
    fun cloudAllowed(context: Context): Boolean = mode(context) == AiMode.ON

    /** Whether AI may read [scope] data (What AI can use). */
    fun allows(context: Context, scope: AiScope): Boolean {
        val settings = AiSettings(context)
        return settings.mode != AiMode.OFF && scope in settings.scopes
    }

    /**
     * Why a request from [surface] can't run, or null when it can. Chats are
     * never stopped by the daily limit: the person is right there asking.
     */
    suspend fun block(context: Context, surface: AiSurface, cloud: Boolean): AiBlock? {
        val settings = AiSettings(context)
        return when {
            settings.mode == AiMode.OFF -> AiBlock.OFF
            cloud && settings.mode != AiMode.ON -> AiBlock.PHONE_ONLY
            surface != AiSurface.CHAT && settings.dailyLimit > 0 &&
                AiLog.countToday(context) >= settings.dailyLimit -> AiBlock.DAILY_LIMIT
            else -> null
        }
    }

    /**
     * Switch AI level. Off and This phone only also turn off the cloud chat and
     * the assistant over apps, so no AI surface stays behind. On turns chat on.
     */
    fun setMode(context: Context, mode: AiMode) {
        val prefs = Prefs(context)
        AiSettings(context).mode = mode
        if (mode == AiMode.ON) {
            prefs.chatGptEnabled = true
        } else {
            prefs.chatGptEnabled = false
            if (prefs.assistantEnabled) {
                prefs.assistantEnabled = false
                AssistantOverlayService.sync(context)
            }
        }
    }
}

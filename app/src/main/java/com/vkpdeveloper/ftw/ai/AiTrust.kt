package com.vkpdeveloper.ftw.ai

import android.content.Context
import com.vkpdeveloper.ftw.data.Prefs

/**
 * Tool groups the person lets chat run without an approval card (C40), from
 * "Always allow" on the card. Only groups whose change can be undone belong
 * here: a trusted call still shows its receipt with Undo. Deletes, lock and
 * screenshot are never listed, so they always ask.
 */
enum class AiTrust(val key: String, val label: String, val tools: Set<String>) {
    LOGS("logs", "Logs", setOf("append_log")),
    ;

    companion object {
        fun forTool(name: String): AiTrust? = entries.firstOrNull { name in it.tools }

        fun trusted(context: Context): Set<AiTrust> {
            val keys = Prefs(context).chatGptAlwaysAllow
            return entries.filterTo(mutableSetOf()) { it.key in keys }
        }

        /** Tool names that run without asking right now. */
        fun trustedTools(context: Context): Set<String> = trusted(context).flatMapTo(mutableSetOf()) { it.tools }

        fun set(context: Context, trust: AiTrust, allowed: Boolean) {
            val prefs = Prefs(context)
            prefs.chatGptAlwaysAllow = if (allowed) prefs.chatGptAlwaysAllow + trust.key else prefs.chatGptAlwaysAllow - trust.key
        }
    }
}

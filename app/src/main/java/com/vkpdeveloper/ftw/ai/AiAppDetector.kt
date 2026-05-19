package com.vkpdeveloper.ftw.ai

import android.content.Context
import android.content.pm.PackageManager

data class AiApp(val packageName: String, val label: String)

object AiAppDetector {

    private val KNOWN_APPS = listOf(
        "com.openai.chatgpt" to "ChatGPT",
        "com.anthropic.claude" to "Claude",
        "com.google.android.apps.bard" to "Gemini",
        "ai.perplexity.app.android" to "Perplexity",
        "com.microsoft.copilot" to "Copilot",
        "com.deepseek.chat" to "DeepSeek",
    )

    @Volatile
    var installedAiApps: List<AiApp> = emptyList()
        private set

    fun scan(context: Context) {
        val pm = context.packageManager
        installedAiApps = KNOWN_APPS.mapNotNull { (pkg, label) ->
            try {
                pm.getPackageInfo(pkg, 0)
                AiApp(pkg, label)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        }
    }

    fun hasAny(): Boolean = installedAiApps.isNotEmpty()
}

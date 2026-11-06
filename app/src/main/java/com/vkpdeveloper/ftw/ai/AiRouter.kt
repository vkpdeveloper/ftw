package com.vkpdeveloper.ftw.ai

import android.content.Context
import com.vkpdeveloper.ftw.ai.providers.AiProviders

/**
 * Quick and Thinking routing (N11): which provider and model a tier uses.
 *
 * - Off: nothing.
 * - This phone only: the on-device model, for every tier.
 * - On: the route picked in Settings > AI > Model, else the signed-in
 *   ChatGPT account.
 *
 * Calculator, currency and date math never reach here: the drawer answers
 * those before asking for a model.
 */
object AiRouter {
    fun route(context: Context, tier: AiTier): AiRoute? {
        val settings = AiSettings(context)
        return when (settings.mode) {
            AiMode.OFF -> null
            AiMode.LOCAL -> AiRoute(AiProviderId.ON_DEVICE)
            AiMode.ON -> when (tier) {
                AiTier.QUICK -> settings.quickRoute
                AiTier.THINKING -> settings.thinkingRoute
            } ?: AiRoute(AiProviderId.CHATGPT)
        }
    }

    /**
     * The key-based route [tier] uses when its key is saved (N09), else null.
     * Chat and the assistant use this in place of a ChatGPT sign-in.
     */
    suspend fun readyKeyRoute(context: Context, tier: AiTier): AiRoute? {
        val route = route(context, tier)?.takeIf { it.provider != AiProviderId.CHATGPT && it.provider.cloud } ?: return null
        return route.takeIf { runCatching { AiProviders.get(context, it.provider).isReady() }.getOrDefault(false) }
    }
}

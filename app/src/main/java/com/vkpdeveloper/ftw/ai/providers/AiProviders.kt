package com.vkpdeveloper.ftw.ai.providers

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiProviderId

object AiProviders {
    fun get(context: Context, id: AiProviderId): AiProvider = when (id) {
        AiProviderId.CHATGPT -> ChatGptProvider(context)
        AiProviderId.OPENAI -> OpenAiKeyProvider(context)
        AiProviderId.ANTHROPIC -> AnthropicKeyProvider(context)
        AiProviderId.GOOGLE, AiProviderId.OPENROUTER, AiProviderId.CUSTOM -> ChatCompletionsProvider(context, id)
        AiProviderId.ON_DEVICE -> OnDeviceProvider()
    }
}

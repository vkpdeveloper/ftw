package com.vkpdeveloper.ftw.ai.providers

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiBlock
import com.vkpdeveloper.ftw.ai.AiBlockedException
import com.vkpdeveloper.ftw.ai.AiProviderId

object AiProviders {
    fun get(context: Context, id: AiProviderId): AiProvider = when (id) {
        AiProviderId.CHATGPT -> ChatGptProvider(context)
        else -> throw AiBlockedException(AiBlock.NO_MODEL)
    }
}

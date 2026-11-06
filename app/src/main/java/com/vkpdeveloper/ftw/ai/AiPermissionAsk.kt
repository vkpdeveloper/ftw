package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * Ask at first use, for AI tools. A tool that needs a permission the person
 * hasn't given calls [ask] and fails with a plain message; the screen showing
 * the conversation (chat) hands the ask to its CapabilityEnabler, so the
 * sheet appears right where the person asked. Screens without one (the
 * assistant over other apps) leave it pending until one shows up.
 */
object AiPermissionAsk {
    data class Ask(val capability: Capability, val why: String)

    private val pending = MutableStateFlow<Ask?>(null)
    val asks: StateFlow<Ask?> = pending.asStateFlow()

    fun ask(capability: Capability, why: String) {
        pending.value = Ask(capability, why)
    }

    /** Hands the pending ask, if any, to [enable] and clears it. */
    fun handTo(enable: EnableCapability) {
        val ask = pending.getAndUpdate { null } ?: return
        enable(ask.capability, ask.why)
    }
}

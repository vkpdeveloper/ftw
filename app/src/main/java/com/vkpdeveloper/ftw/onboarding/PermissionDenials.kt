package com.vkpdeveloper.ftw.onboarding

import android.os.Build
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability

/**
 * Android stops showing its permission dialog once a permission is refused
 * for good; after that only App info can turn it on. Nothing reads that state
 * back directly, so it is worked out from the rationale flag around an ask.
 */
internal object PermissionDenials {
    /**
     * After a refusal: no refused permission still gets a rationale, and
     * either one did just before this ask or CalmOS has asked before. A first
     * dialog that was only dismissed matches neither, so it is not counted.
     */
    fun wontAskAgain(rationaleBefore: Boolean, rationaleAfter: Boolean, askedBefore: Boolean): Boolean =
        !rationaleAfter && (rationaleBefore || askedBefore)

    /** Where in App info to turn [capability] on, with Android's own name for it. */
    fun appInfoLine(capability: Capability, name: String, sdk: Int = Build.VERSION.SDK_INT): String {
        if (capability == Capability.POST_NOTIFICATIONS) return "Turn on notifications for $name in App info > Notifications."
        val label = androidLabel(capability, sdk) ?: return "Turn it on for $name in App info > Permissions."
        return "Turn on $label for $name in App info > Permissions."
    }

    private fun androidLabel(capability: Capability, sdk: Int): String? = when (capability) {
        Capability.CONTACTS -> "Contacts"
        Capability.MICROPHONE -> "Microphone"
        Capability.CALENDAR -> "Calendar"
        Capability.CALL_PHONE, Capability.PHONE_CALLS -> "Phone"
        Capability.CALL_LOG -> "Call logs"
        Capability.SMS, Capability.TEXTS -> "SMS"
        Capability.PHOTOS, Capability.PHONE_FILES -> when {
            sdk >= Build.VERSION_CODES.TIRAMISU && capability == Capability.PHOTOS -> "Photos and videos"
            sdk >= Build.VERSION_CODES.Q -> "Files and media"
            else -> "Storage"
        }
        else -> null
    }
}

package com.vkpdeveloper.ftw.link

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability

/**
 * What the phone can do for a computer right now, as `hello.features`
 * names. A feature behind a switch in Settings > Computers counts only
 * while its switch is on and Android has granted what it needs.
 */
object LinkFeatures {
    fun current(context: Context): List<String> {
        val prefs = Prefs(context)
        fun granted(capability: Capability) = PermissionStatus.isGranted(context, prefs, capability)
        val listener = granted(Capability.NOTIFICATION_LISTENER)
        return buildList {
            if (notifications(context)) add("notifications")
            if (listener || PermissionStatus.isSmsGranted(context)) add("otp")
            if (LinkSms.ready(context)) add("sms")
            if (calls(context)) add("calls")
            add("clipboard")
            add("files")
            add("links")
            if (photos(context)) add("photos")
            if (LinkPhoneFiles.enabled(context)) add("phonefiles")
            add("device")
            if (listener) add("media")
            add("apps")
            add("deep")
            add("profiles")
            add("sync")
            if (screenTime(context)) add("screentime")
            if (AiGate.cloudAllowed(context)) {
                add("assistant")
                add("chats")
            }
            add("screen")
        }
    }

    fun notifications(context: Context): Boolean {
        val prefs = Prefs(context)
        return prefs.companionNotifications &&
            PermissionStatus.isGranted(context, prefs, Capability.NOTIFICATION_LISTENER)
    }

    fun calls(context: Context): Boolean {
        val prefs = Prefs(context)
        return prefs.companionCalls && PermissionStatus.isGranted(context, prefs, Capability.PHONE_CALLS)
    }

    fun photos(context: Context): Boolean {
        val prefs = Prefs(context)
        return prefs.companionPhotos && PermissionStatus.isPhotosGranted(context)
    }

    fun screenTime(context: Context): Boolean {
        val prefs = Prefs(context)
        return prefs.companionScreenTime && PermissionStatus.isGranted(context, prefs, Capability.USAGE_STATS)
    }
}

package com.vkpdeveloper.ftw.link

import android.content.Context
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.analytics.Analytics.Feature
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability

/**
 * What the phone can do for a computer right now, as `hello.features`
 * names. A feature behind a switch in Settings > Computers counts only
 * while its switch is on and Android has granted what it needs.
 */
object LinkFeatures {
    /** Videos in photos.recent. Sent only to a computer whose hello lists it, so older ones never see one. */
    const val VIDEOS = "videos"

    /** Picture and group texts, and call history: full build only, like `sms` and `phonefiles`. */
    const val MMS = "mms"
    const val CALL_LOG = "calllog"

    fun current(context: Context): List<String> {
        val prefs = Prefs(context)
        fun granted(capability: Capability) = PermissionStatus.isGranted(context, prefs, capability)
        val listener = granted(Capability.NOTIFICATION_LISTENER)
        return buildList {
            if (notifications(context)) {
                add("notifications")
                add(LinkNotifHistory.FEATURE)
            }
            if (listener || PermissionStatus.isSmsGranted(context)) add("otp")
            if (LinkSms.ready(context)) {
                add("sms")
                add(MMS)
                add(SmsReadSync.FEATURE)
            }
            if (calls(context)) add("calls")
            if (LinkContacts.granted(context)) add(LinkContacts.FEATURE)
            if (LinkCallLog.ready(context)) add(CALL_LOG)
            if (prefs.companionClipboard) add("clipboard")
            add(LinkClipboard.IMAGE_FEATURE)
            add("files")
            add("links")
            if (photos(context)) add("photos")
            if (photos(context) && PermissionStatus.isVideosGranted(context)) add(VIDEOS)
            if (LinkPhoneFiles.enabled(context)) {
                add("phonefiles")
                add(LinkPhoneFiles.SEARCH_FEATURE)
                add(LinkPhoneFiles.MANAGER_FEATURE)
                add(LinkPhoneFiles.REPLACE_FEATURE)
                add(LinkPhoneFiles.RANGE_FEATURE)
            }
            add("device")
            add(LinkSystem.FEATURE)
            add(LinkSystem.CLOCK_FEATURE)
            add(LinkGlance.FEATURE)
            if (listener) add("media")
            if (LinkProximity.listed(context)) add(LinkProximity.FEATURE)
            if (LinkUnlock.unlockAvailable(context)) add(LinkUnlock.UNLOCK_FEATURE)
            if (LinkUnlock.sudoAvailable(context)) {
                add(LinkUnlock.SUDO_FEATURE)
                add(LinkUnlock.KEYCHAIN_FEATURE)
            }
            add("apps")
            add(LinkAppsChanged.FEATURE)
            add(LinkLauncher.FEATURE)
            add("deep")
            add("profiles")
            add("sync")
            if (screenTime(context)) add("screentime")
            if (AiGate.cloudAllowed(context)) {
                add("assistant")
                add("chats")
            }
            add("screen")
            add(LiveTargets.FEATURE)
            add(ShareHold.FEATURE)
            add(PhoneWake.FEATURE)
            if (MirrorAudio.supported()) {
                add(MirrorAudio.FEATURE)
                add(PhoneMute.FEATURE)
            }
            add(MirrorTests.FEATURE)
            add(MirrorStatusBar.FEATURE)
            add(ShareProtection.FEATURE)
            if (LinkControl.available(context)) {
                add(LinkControl.FEATURE)
                add(LinkControl.RESUME_FEATURE)
            }
            if (LinkPinch.available(context)) add(LinkPinch.FEATURE)
            if (LinkControl.available(context) && LinkTyping.supported()) add(LinkTyping.FEATURE)
            // Listed whenever the build has it, so a computer can tell "turn it on" from "needs the full build".
            if (BuildConfig.PHONE_SYNC_FULL) {
                add(LinkAgent.FEATURE)
                add(AgentInstall.FEATURE)
                add(AgentWait.FEATURE)
                add(AgentDo.FEATURE)
                add(AgentWait.HANDOFF_FEATURE)
                // Only while Settings > Labs > Dev Mode is on, so agents get its tools only then.
                if (DevMode.enabled(context)) {
                    add(DevMode.FEATURE)
                    add(DevSwitches.FEATURE)
                    add(DevMode.DROP_FEATURE)
                    add(DevMode.INSPECT_FEATURE)
                    add(DevRecorder.FEATURE)
                }
            }
            if (camera(context)) add(LinkCamera.FEATURE)
            add(PhoneMic.FEATURE)
            add(PhoneHeadset.FEATURE)
            add(LinkSame.FEATURE)
            add(LinkWire.ZJSON)
            add(AckWindow.FEATURE)
            add(LinkKeepAlive.FEATURE)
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

    fun camera(context: Context): Boolean = Prefs(context).companionCamera && LinkCamera.available(context)

    fun screenTime(context: Context): Boolean {
        val prefs = Prefs(context)
        return prefs.companionScreenTime && PermissionStatus.isGranted(context, prefs, Capability.USAGE_STATS)
    }

    /** The feature group a computer's message belongs to, for usage stats. Null for session messages. */
    fun usageOf(type: String): Feature? = when (type.substringBefore('.')) {
        "launcher" -> Feature.COMPUTER_APPS
        // Asked by the computer on its own.
        "notif", "app" -> if (type == LinkNotifHistory.REQUEST) null else if (type == "app.open" || type == "app.shortcuts") Feature.COMPUTER_APPS else Feature.COMPUTER_NOTIFICATIONS
        "sms", "mms" -> Feature.COMPUTER_SMS
        "call", "contacts", "calllog" -> Feature.COMPUTER_CALLS
        "photos" -> Feature.COMPUTER_PHOTOS
        "files" -> Feature.COMPUTER_PHONE_FILES
        "device", "ringer", "dnd", "find", "system", "clock" -> Feature.COMPUTER_DEVICE
        "media" -> Feature.COMPUTER_MEDIA
        "apps" -> Feature.COMPUTER_APPS
        "deep" -> Feature.COMPUTER_DEEP
        "profile" -> Feature.COMPUTER_PROFILES
        "sync" -> Feature.COMPUTER_SYNC
        "screentime" -> Feature.COMPUTER_SCREEN_TIME
        "assistant" -> Feature.COMPUTER_ASSISTANT
        "chats" -> Feature.COMPUTER_CHATS
        "screen" -> Feature.COMPUTER_SCREEN
        "camera" -> if (type == "camera.capture" || type == "camera.start") Feature.COMPUTER_CAMERA else null
        "clip" -> Feature.COMPUTER_CLIPBOARD
        "link" -> Feature.COMPUTER_LINKS
        "file" -> Feature.COMPUTER_FILES
        else -> null
    }
}

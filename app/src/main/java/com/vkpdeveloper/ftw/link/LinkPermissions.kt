package com.vkpdeveloper.ftw.link

import android.content.Context
import androidx.core.content.edit
import com.vkpdeveloper.ftw.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * One thing a paired computer may or may not use, chosen per computer in
 * Settings > Computers > (a computer). [features] are the `hello.features`
 * names it covers and [types] the message types, where a type ending in `.`
 * covers every type that starts with it.
 */
data class LinkAccess(
    val key: String,
    val title: String,
    val features: Set<String>,
    val types: Set<String>,
    /** What a computer gets before anyone chooses. On keeps what pairing gave before this existed. */
    val defaultOn: Boolean = true,
    /** Only the full build has it, so the Play build doesn't list it. */
    val fullOnly: Boolean = false,
) {
    fun covers(type: String): Boolean = types.any { if (it.endsWith(".")) type.startsWith(it) else type == it }
}

/**
 * Per-computer access, on top of the switches in Settings > Computers that
 * apply to every computer. The phone filters `hello.features` for each
 * computer, refuses its requests with `denied`, and holds back events, so a
 * computer never sees what it may not use. Anything no [LinkAccess] covers
 * (the session, streams, `app.icon`, and features newer than this list)
 * stays open; a new feature gates itself by adding one entry to [all].
 *
 * App state, not config: like [LinkPeers], choices belong to one computer's
 * key and live in their own prefs file that no backup copies.
 */
object LinkPermissions {
    private const val FILE = "link_access"
    /** Switches of features taken out: Passwords and SSH keys ([RetiredSecrets]). */
    private val RETIRED = setOf(RetiredSecrets.ACCESS)
    private const val DENIED = "Turned off for this computer in Settings > Computers on the phone"

    val all: List<LinkAccess> = listOf(
        LinkAccess("notifications", "Notifications", setOf("notifications", LinkNotifHistory.FEATURE), setOf("notif.", "live.state")),
        LinkAccess("codes", "Sign-in codes", setOf("otp"), setOf("otp")),
        LinkAccess("messages", "Text messages", setOf("sms", LinkFeatures.MMS, SmsReadSync.FEATURE), setOf("sms.", "mms."), fullOnly = true),
        LinkAccess("calls", "Calls and contacts", setOf("calls", LinkFeatures.CALL_LOG, LinkContacts.FEATURE), setOf("call.", "contacts.", "calllog.")),
        LinkAccess("clipboard", "Clipboard", setOf("clipboard", LinkClipboard.IMAGE_FEATURE), setOf("clip.")),
        LinkAccess("files", "Send files and links", setOf("files", "links"), setOf("file.offer", "link.open")),
        LinkAccess("photos", "Photos and videos", setOf("photos", LinkFeatures.VIDEOS), setOf("photos.")),
        LinkAccess("phonefiles", "Phone files", setOf("phonefiles", LinkPhoneFiles.SEARCH_FEATURE, LinkPhoneFiles.MANAGER_FEATURE, LinkPhoneFiles.REPLACE_FEATURE, LinkPhoneFiles.RANGE_FEATURE), setOf("files."), fullOnly = true),
        LinkAccess("device", "Battery, ringer, volume and Find my phone", setOf("device", LinkSystem.FEATURE, LinkSystem.CLOCK_FEATURE, LinkGlance.FEATURE), setOf("device.", "ringer.", "dnd.", "find.", "system.", "clock.")),
        LinkAccess("media", "Music", setOf("media"), setOf("media.")),
        LinkAccess("apps", "Open apps", setOf("apps", LinkLauncher.FEATURE, LinkAppsChanged.FEATURE), setOf("apps.", "app.open", "app.shortcuts", "launcher.")),
        LinkAccess("calm", "Deep mode and profiles", setOf("deep", "profiles"), setOf("deep.", "profile.")),
        LinkAccess("lists", "Tasks, notes, habits and spends", setOf("sync"), setOf("sync.")),
        LinkAccess("screentime", "Screen time", setOf("screentime"), setOf("screentime.")),
        LinkAccess("assistant", "Assistant and chats", setOf("assistant", "chats"), setOf("assistant.", "chats.")),
        LinkAccess("screen", "Phone screen", setOf("screen", MirrorAudio.FEATURE, PhoneMute.FEATURE, LiveTargets.FEATURE, ShareHold.FEATURE, PhoneWake.FEATURE, MirrorTests.FEATURE, MirrorStatusBar.FEATURE, ShareProtection.FEATURE), setOf("screen.")),
        LinkAccess(LinkControl.ACCESS, "Control the phone", setOf(LinkControl.FEATURE, LinkControl.RESUME_FEATURE, LinkTyping.FEATURE, LinkPinch.FEATURE), setOf("control.")),
        // Off until the person turns it on for that computer: it is agent control's on switch.
        LinkAccess(LinkAgent.ACCESS, "AI agents", setOf(LinkAgent.FEATURE, AgentInstall.FEATURE, AgentWait.FEATURE, AgentWait.HANDOFF_FEATURE, AgentDo.FEATURE, DevMode.FEATURE, DevSwitches.FEATURE, DevMode.DROP_FEATURE, DevMode.INSPECT_FEATURE, DevRecorder.FEATURE), setOf("agent.", "dev."), defaultOn = false, fullOnly = true),
        LinkAccess("camera", "Phone camera", setOf(LinkCamera.FEATURE), setOf("camera.")),
        LinkAccess("nearby", "Nearby", setOf(LinkProximity.FEATURE), setOf("proximity.")),
        // Both off until the person turns them on for that computer: each lets the phone stand in for a password.
        LinkAccess(LinkUnlock.UNLOCK_ACCESS, "Unlock this computer", setOf(LinkUnlock.UNLOCK_FEATURE, LinkUnlock.KEYCHAIN_FEATURE), setOf("unlock."), defaultOn = false),
        LinkAccess(LinkUnlock.SUDO_ACCESS, "Approve admin commands", setOf(LinkUnlock.SUDO_FEATURE), setOf("sudo."), defaultOn = false),
        // Off until the person turns it on for that computer: it lets that computer hear the phone's mic.
        LinkAccess(PhoneMic.ACCESS, "Use the phone as a mic", setOf(PhoneMic.FEATURE), setOf("mic."), defaultOn = false),
        LinkAccess(PhoneHeadset.ACCESS, "Play the computer's sound", setOf(PhoneHeadset.FEATURE), setOf("headset."), defaultOn = false),
    )

    /** What a computer's own page lists: everything this build can share. */
    val shown: List<LinkAccess> get() = if (BuildConfig.PHONE_SYNC_FULL) all else all.filterNot { it.fullOnly }

    /** Per computer fingerprint, the choices made so far: key -> on. */
    private val mutable = MutableStateFlow<Map<String, Map<String, Boolean>>>(emptyMap())
    val choices: StateFlow<Map<String, Map<String, Boolean>>> = mutable
    @Volatile private var loaded = false

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = file(context)
            val saved = prefs.all.mapNotNull { (fingerprint, value) ->
                val json = runCatching { JSONObject(value as? String ?: return@mapNotNull null) }.getOrNull() ?: return@mapNotNull null
                fingerprint to json.keys().asSequence().associateWith { json.optBoolean(it, true) }
            }.toMap()
            mutable.value = saved.mapValues { (_, choices) -> choices - RETIRED }
            // Switches for features that are gone leave the file too.
            val stale = saved.filterValues { choices -> RETIRED.any(choices::containsKey) }
            if (stale.isNotEmpty()) prefs.edit { stale.forEach { (fingerprint, choices) -> putString(fingerprint, toJson(choices - RETIRED)) } }
            loaded = true
        }
    }

    fun isOn(context: Context, fingerprint: String, access: LinkAccess): Boolean {
        ensureLoaded(context)
        return mutable.value[fingerprint]?.get(access.key) ?: access.defaultOn
    }

    /** The access [type] needs; for `file.offer`, a clipboard image counts as clipboard. */
    fun accessFor(type: String, message: JSONObject? = null): LinkAccess? {
        if (type == "file.offer" && message?.optBoolean("clip") == true) return all.first { it.key == "clipboard" }
        return all.firstOrNull { it.covers(type) }
    }

    /** Whether [fingerprint] may send or receive a message of [type]. */
    fun allows(context: Context, fingerprint: String, type: String, message: JSONObject? = null): Boolean {
        val access = accessFor(type, message) ?: return true
        return isOn(context, fingerprint, access)
    }

    /** [hello] with only the features [fingerprint] may use. */
    fun filterHello(context: Context, fingerprint: String, hello: JSONObject): JSONObject {
        val list = hello.optJSONArray("features") ?: return hello
        val off = all.filterNot { isOn(context, fingerprint, it) }.flatMap { it.features }.toSet()
        if (off.isEmpty()) return hello
        val kept = JSONArray()
        for (i in 0 until list.length()) list.optString(i).takeIf { it !in off }?.let(kept::put)
        return JSONObject(hello.toString()).put("features", kept)
    }

    fun deniedError() = LinkError.denied(DENIED)

    /**
     * Turns [access] on or off for [fingerprint]. A connected computer gets
     * a new hello; one that lost access reconnects, so nothing it already
     * shows from that feature stays on its screen.
     */
    fun set(context: Context, fingerprint: String, access: LinkAccess, on: Boolean) {
        ensureLoaded(context)
        val next = (mutable.value[fingerprint].orEmpty() + (access.key to on))
        save(context, fingerprint, next)
        // Turning unlock off drops the key the computer's sealed password needs, so it opens no more.
        if (access.key == LinkUnlock.UNLOCK_ACCESS && !on) LinkUnlock.forget(context, fingerprint)
        Link.readyConnections.filter { it.fingerprint == fingerprint }.forEach { connection ->
            if (on) Link.helloTo(connection) else connection.close()
        }
    }

    /** The computer was unpaired. */
    fun forget(context: Context, fingerprint: String) {
        ensureLoaded(context)
        mutable.value = mutable.value - fingerprint
        file(context).edit { remove(fingerprint) }
        LinkUnlock.forget(context, fingerprint)
        LinkNotifHistory.forget(context, fingerprint)
    }

    fun clear(context: Context) {
        // Same lock as ensureLoaded, so its rewrite of stale switches can't put back what this clears.
        synchronized(this) {
            mutable.value = emptyMap()
            file(context).edit { clear() }
            loaded = true
        }
        LinkUnlock.clear(context)
        LinkNotifHistory.clear(context)
    }

    private fun save(context: Context, fingerprint: String, choices: Map<String, Boolean>) {
        mutable.value = mutable.value + (fingerprint to choices)
        file(context).edit { putString(fingerprint, toJson(choices)) }
    }

    private fun toJson(choices: Map<String, Boolean>): String =
        JSONObject().apply { choices.forEach { (key, on) -> put(key, on) } }.toString()

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}

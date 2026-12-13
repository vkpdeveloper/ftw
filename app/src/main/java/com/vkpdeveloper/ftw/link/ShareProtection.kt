package com.vkpdeveloper.ftw.link

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import org.json.JSONObject

/**
 * `mirror.protection`: from Android 15 the phone blacks out a screen share
 * while a notification shows, unless Developer options > Disable screen
 * share protections is on. The phone says in its `screen.start` and
 * `screen.resume` replies whether that protection is on, so the computer can
 * point to the switch. Below Android 15 there is no such protection and the
 * reply says nothing. Read as each share starts and each time it is taken
 * back, so a switch turned on meanwhile counts.
 */
object ShareProtection {
    const val FEATURE = "mirror.protection"
    const val FIELD = "protection"

    /**
     * The global setting behind that developer option, as AOSP names it
     * (hidden in the SDK). 1 turns the protections off. Some builds don't let
     * apps read it, or don't have it; the phone then says it doesn't know.
     */
    const val SETTING = "disable_screen_share_protections_for_apps_and_notifications"

    const val ON = "on"
    const val OFF = "off"
    const val UNKNOWN = "unknown"

    private const val TAG = "ShareProtection"

    /** Adds what the phone knows to a share's [reply] for [connection]; nothing to a computer that doesn't list the feature. */
    fun addTo(reply: JSONObject, context: Context, connection: LinkConnection): JSONObject {
        if (FEATURE !in connection.remoteFeatures) return reply
        val sdk = Build.VERSION.SDK_INT
        if (sdk < Build.VERSION_CODES.VANILLA_ICE_CREAM) return reply
        val raw = runCatching { Settings.Global.getString(context.contentResolver, SETTING) }
            .onFailure { Log.d(TAG, "Could not read the setting", it) }
        state(sdk, raw.getOrNull(), raw.isFailure)?.let { reply.put(FIELD, it) }
        return reply
    }

    /**
     * What the reply says on Android [sdk], from the setting's [raw] value:
     * null below Android 15, where there is no protection. A read that
     * [failed], a missing value or one that is not a number is unknown.
     * 0 leaves the protection on; any other number turns it off, as Android
     * reads it.
     */
    fun state(sdk: Int, raw: String?, failed: Boolean = false): String? {
        if (sdk < Build.VERSION_CODES.VANILLA_ICE_CREAM) return null
        if (failed || raw == null) return UNKNOWN
        val value = raw.trim().toIntOrNull() ?: return UNKNOWN
        return if (value == 0) ON else OFF
    }
}

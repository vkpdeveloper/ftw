package com.vkpdeveloper.ftw.link.calls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Call history from Android's call log, in the protocol's `calllog` shape.
 * Off until the person turns on Call history in Link and allows the call
 * log, so nothing leaves the phone without both.
 */
object CallsStore {
    private const val PREFS = "link"
    private const val ENABLED = "calls_enabled"

    val permissions = arrayOf(Manifest.permission.READ_CALL_LOG)

    fun enabled(context: Context): Boolean = context.getSharedPreferences(PREFS, 0).getBoolean(ENABLED, false)

    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, 0).edit().putBoolean(ENABLED, on).apply()
        CallsLinkService.readyChanged(context)
    }

    fun granted(context: Context): Boolean = permissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    fun ready(context: Context): Boolean = enabled(context) && granted(context)

    fun error(code: String, msg: String): String =
        JSONObject().put("error", JSONObject().put("code", code).put("msg", msg)).toString()

    /** Newest first, older than [before] when it is set. */
    fun history(context: Context, before: Long, limit: Int): JSONObject {
        val calls = JSONArray()
        val selection = if (before > 0) "${CallLog.Calls.DATE} < ?" else null
        val args = if (before > 0) arrayOf(before.toString()) else null
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(
                CallLog.Calls._ID,
                CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION,
                CallLog.Calls.NEW,
                CallLog.Calls.NUMBER_PRESENTATION,
                CallLog.Calls.FEATURES,
            ),
            selection,
            args,
            "${CallLog.Calls.DATE} DESC",
        )?.use { cursor ->
            while (cursor.moveToNext() && calls.length() < limit) {
                val type = typeName(cursor.getInt(3))
                val shown = cursor.getInt(7).let { it == 0 || it == CallLog.Calls.PRESENTATION_ALLOWED }
                val number = if (shown) cursor.getString(1).orEmpty() else ""
                calls.put(
                    JSONObject()
                        .put("callId", cursor.getLong(0).toString())
                        .put("number", number)
                        .put("type", type)
                        .put("time", cursor.getLong(4))
                        .put("duration", cursor.getLong(5) * 1000)
                        .apply {
                            cursor.getString(2)?.takeIf { it.isNotBlank() }?.let { put("name", it) }
                            if (!shown || number.isBlank()) put("hidden", true)
                            if (type == "missed" && cursor.getInt(6) != 0) put("new", true)
                            if (cursor.getInt(8) and CallLog.Calls.FEATURES_VIDEO != 0) put("video", true)
                        },
                )
            }
        }
        return JSONObject().put("calls", calls)
    }

    /** Android's call types as the protocol names them. Answered elsewhere counts as incoming. */
    fun typeName(type: Int): String = when (type) {
        CallLog.Calls.OUTGOING_TYPE -> "out"
        CallLog.Calls.MISSED_TYPE -> "missed"
        CallLog.Calls.VOICEMAIL_TYPE -> "voicemail"
        CallLog.Calls.REJECTED_TYPE -> "rejected"
        CallLog.Calls.BLOCKED_TYPE -> "blocked"
        else -> "in"
    }
}

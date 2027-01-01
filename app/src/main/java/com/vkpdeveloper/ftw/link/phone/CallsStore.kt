package com.vkpdeveloper.ftw.link.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.LinkError
import org.json.JSONArray
import org.json.JSONObject

/**
 * Call history from Android's call log, in the protocol's `calllog` shape.
 * Off until the person turns on Call history in Settings > Computers and
 * allows the call log, so nothing leaves the phone without both. Only the
 * full build can: it is the one that declares READ_CALL_LOG.
 */
object CallsStore {
    val permissions = arrayOf(Manifest.permission.READ_CALL_LOG)

    fun enabled(context: Context): Boolean = BuildConfig.PHONE_SYNC_FULL && Prefs(context).companionCallLog

    fun granted(context: Context): Boolean = permissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    fun ready(context: Context): Boolean = enabled(context) && granted(context)

    /** Throws the error a computer gets while call history is off or not allowed. */
    fun check(context: Context) {
        if (!BuildConfig.PHONE_SYNC_FULL) throw LinkError.unsupported("This version of CalmOS can't share call history")
        if (!enabled(context)) throw LinkError.denied("Call history is off in Settings > Computers on the phone")
        if (!granted(context)) throw LinkError.denied("Allow call history for CalmOS in Settings > Computers on the phone")
    }

    /** Newest first, older than [before] and from [after] on when they are set. */
    fun history(context: Context, before: Long, limit: Int, after: Long = 0): JSONObject {
        val calls = JSONArray()
        val (where, args) = selection(before, after)
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI.buildUpon().appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, limit.toString()).build(),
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
            where,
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

    /** The call log query for [before] (older than) and [after] (at or after), each skipped when 0. */
    internal fun selection(before: Long, after: Long): Pair<String?, Array<String>?> {
        val clauses = ArrayList<String>()
        val args = ArrayList<String>()
        if (before > 0) {
            clauses += "${CallLog.Calls.DATE} < ?"
            args += before.toString()
        }
        if (after > 0) {
            clauses += "${CallLog.Calls.DATE} >= ?"
            args += after.toString()
        }
        if (clauses.isEmpty()) return null to null
        return clauses.joinToString(" AND ") to args.toTypedArray()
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

package com.vkpdeveloper.ftw.link

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.Person
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executor

/**
 * `calls`: ringing, active and idle from the phone's call state; answer and
 * decline through Telecom (ANSWER_PHONE_CALLS); dialing with CALL_PHONE.
 *
 * Android only gives the caller's number to apps with the call log
 * permission, which the launcher does not hold (Play's Call Log policy), so
 * the name and number come from the phone app's own call notification.
 */
object LinkCalls {
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var state = "idle"
    @Volatile private var callerName: String? = null
    @Volatile private var callerNumber: String? = null
    private var callback: Any? = null

    fun start(context: Context) {
        if (callback != null || !LinkFeatures.calls(context)) return
        val telephony = context.getSystemService(TelephonyManager::class.java) ?: return
        callback = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val listener = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) = changed(state)
                }
                telephony.registerTelephonyCallback(Executor { handler.post(it) }, listener)
                listener
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) = changed(state)
                }
                @Suppress("DEPRECATION")
                telephony.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
                listener
            }
        }.getOrNull()
    }

    fun stop(context: Context) {
        val telephony = context.getSystemService(TelephonyManager::class.java) ?: return
        when (val registered = callback) {
            null -> return
            is PhoneStateListener -> @Suppress("DEPRECATION") telephony.listen(registered, PhoneStateListener.LISTEN_NONE)
            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                telephony.unregisterTelephonyCallback(registered as TelephonyCallback)
            }
        }
        callback = null
    }

    private fun changed(callState: Int) {
        state = when (callState) {
            TelephonyManager.CALL_STATE_RINGING -> "ringing"
            TelephonyManager.CALL_STATE_OFFHOOK -> "active"
            else -> "idle"
        }
        if (state == "idle") {
            callerName = null
            callerNumber = null
        }
        // The phone app posts its notification a beat after the state changes.
        handler.postDelayed({ Link.broadcast(stateJson()) }, if (state == "ringing") 600L else 0L)
    }

    fun stateJson(): JSONObject = JSONObject()
        .put("t", "call.state")
        .put("state", state)
        .apply {
            callerNumber?.let { put("number", it) }
            callerName?.let { put("name", it) }
        }

    /** The phone app's call notification: its title is the caller, its person may carry the number. */
    fun onNotification(context: Context, sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (n.category != Notification.CATEGORY_CALL) return
        if (sbn.packageName != LinkNotifications.dialerPackage(context)) return
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        val number = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BundleCompat.getParcelable(n.extras, Notification.EXTRA_CALL_PERSON, Person::class.java)
                ?.uri?.takeIf { it.startsWith("tel:") }?.removePrefix("tel:")?.let(Uri::decode)
        } else null
        val looksLikeNumber = title?.matches(Regex("[+\\d\\s()-]{5,}")) == true
        val changed = title != callerName || number != callerNumber
        callerName = title?.takeIf { it.isNotBlank() && !looksLikeNumber }
        callerNumber = number ?: title?.takeIf { looksLikeNumber }
        if (changed && state != "idle") Link.broadcast(stateJson())
    }

    fun onNotificationRemoved(sbn: StatusBarNotification) = Unit

    @SuppressLint("MissingPermission")
    fun answer(context: Context) {
        requireCalls(context)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) throw LinkError.unsupported("Needs Android 8")
        if (state != "ringing") throw LinkError.notFound("Nothing is ringing")
        context.getSystemService(TelecomManager::class.java).acceptRingingCall()
    }

    @SuppressLint("MissingPermission")
    fun decline(context: Context) {
        requireCalls(context)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) throw LinkError.unsupported("Needs Android 9")
        @Suppress("DEPRECATION")
        if (!context.getSystemService(TelecomManager::class.java).endCall()) throw LinkError.notFound("No call to end")
    }

    @SuppressLint("MissingPermission")
    fun dial(context: Context, number: String) {
        if (!granted(context, Manifest.permission.CALL_PHONE)) throw LinkError.denied("Phone calls are off for ftw")
        val clean = number.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (clean.isBlank()) throw LinkError.failed("That is not a number")
        context.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", clean, null), null)
    }

    fun searchContacts(context: Context, query: String): JSONObject {
        if (!granted(context, Manifest.permission.READ_CONTACTS)) throw LinkError.denied("Contacts are off for ftw")
        val byName = LinkedHashMap<String, MutableList<String>>()
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(query.trim()))
        context.contentResolver.query(
            uri,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext() && byName.size < 20) {
                val name = cursor.getString(0) ?: continue
                val number = cursor.getString(1) ?: continue
                val numbers = byName.getOrPut(name) { mutableListOf() }
                if (numbers.none { it.filter(Char::isDigit) == number.filter(Char::isDigit) }) numbers += number
            }
        }
        val contacts = JSONArray()
        byName.forEach { (name, numbers) -> contacts.put(JSONObject().put("name", name).put("numbers", JSONArray(numbers))) }
        return JSONObject().put("contacts", contacts)
    }

    private fun requireCalls(context: Context) {
        if (!LinkFeatures.calls(context)) throw LinkError.denied("Calls are off in Settings > Computers")
    }

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

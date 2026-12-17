package com.vkpdeveloper.ftw.link

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.Person
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.service.notification.StatusBarNotification
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executor

/**
 * `calls`: ringing, active and idle from the phone's call state; answer and
 * decline through Telecom (ANSWER_PHONE_CALLS); dialing with CALL_PHONE.
 *
 * Android only gives the caller's number to apps with the call log
 * permission, which the launcher does not hold (Play's Call Log policy), so
 * the name and number come from the call notification on the phone.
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

    /** The newest call notification names the caller. */
    fun onNotification(context: Context, sbn: StatusBarNotification) {
        val caller = callerOf(sbn.notification ?: return, sbn.packageName, context.packageName) ?: return
        val changed = caller.name != callerName || caller.number != callerNumber
        callerName = caller.name
        callerNumber = caller.number
        if (changed && state != "idle") Link.broadcast(stateJson())
    }

    data class Caller(val name: String?, val number: String?)

    private val NUMBER = Regex("[+\\d\\s().-]{5,}")

    /**
     * Who is calling, from any app's call notification: the phone app (which
     * on many phones is not the default dialer package, the call screen posts
     * it) or a calling app like WhatsApp. The call person comes first, then
     * the title. Null when it isn't a call notification.
     */
    internal fun callerOf(n: Notification, packageName: String, ownPackage: String): Caller? {
        if (n.category != Notification.CATEGORY_CALL || packageName == ownPackage) return null
        val person = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BundleCompat.getParcelable(n.extras, Notification.EXTRA_CALL_PERSON, Person::class.java)
        } else null
        val personNumber = person?.uri?.takeIf { it.startsWith("tel:") }?.removePrefix("tel:")?.let(Uri::decode)?.let(::clean)
        val label = clean(person?.name?.toString()) ?: clean(n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        val labelIsNumber = label?.matches(NUMBER) == true
        val caller = Caller(
            name = label?.takeUnless { labelIsNumber },
            number = personNumber ?: label?.takeIf { labelIsNumber },
        )
        return caller.takeIf { it.name != null || it.number != null }
    }

    /** Phone apps wrap numbers in direction marks (U+202A..U+202C), which hide them from a number match. */
    private fun clean(text: String?): String? =
        text?.filterNot { Character.getType(it) == Character.FORMAT.toInt() }?.trim()?.takeIf { it.isNotEmpty() }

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

    /** A SIM (or other calling account) the phone can call from; [slot] counts from 1. */
    internal data class Sim(val slot: Int, val label: String, val handle: PhoneAccountHandle?)

    /**
     * `call.dial`: the call placed from [sim] ("1", "sim 2" or a carrier's name)
     * when given. On a phone with several SIMs and none chosen for calls, which
     * would only open the system's SIM chooser, nothing is placed and the
     * error lists the SIMs. Then it waits up to [DIAL_WAIT_MS] for the call to
     * start: `placed` says whether it did, absent when the phone can't tell.
     */
    @SuppressLint("MissingPermission")
    suspend fun dial(context: Context, number: String, sim: String): JSONObject {
        if (!granted(context, Manifest.permission.CALL_PHONE)) throw LinkError.denied("Phone calls are off for CalmOS")
        val clean = number.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (clean.isBlank()) throw LinkError.failed("That is not a number")
        val telecom = context.getSystemService(TelecomManager::class.java)
        val sims = sims(context, telecom)
        val chosen = if (sim.isBlank()) null else pickSim(sims, sim) ?: throw LinkError.notFound("No SIM matches \"${sim.trim()}\". ${simList(sims)}")
        if (chosen == null && sims.size > 1 && defaultAccount(context, telecom) == null) {
            throw LinkError.failed("The phone asks which SIM to call from each time. Say which: ${simList(sims)}")
        }
        val extras = Bundle()
        chosen?.handle?.let { extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, it) }
        val watching = callback != null && state == "idle"
        telecom.placeCall(Uri.fromParts("tel", clean, null), extras)
        val out = JSONObject().put("sims", JSONArray(sims.map { JSONObject().put("slot", it.slot).put("label", it.label) }))
        chosen?.let { out.put("sim", JSONObject().put("slot", it.slot).put("label", it.label)) }
        if (!watching) return out
        val start = System.currentTimeMillis()
        while (state != "active" && System.currentTimeMillis() - start < DIAL_WAIT_MS) delay(DIAL_STEP_MS)
        return out.put("placed", state == "active")
    }

    private const val DIAL_WAIT_MS = 4_000L
    private const val DIAL_STEP_MS = 100L

    @SuppressLint("MissingPermission")
    private fun sims(context: Context, telecom: TelecomManager): List<Sim> {
        if (!granted(context, Manifest.permission.READ_PHONE_STATE)) return emptyList()
        val handles = runCatching { telecom.callCapablePhoneAccounts }.getOrNull().orEmpty()
        val telephony = context.getSystemService(TelephonyManager::class.java)
        val subs = context.getSystemService(SubscriptionManager::class.java)
        return handles.mapIndexed { k, handle ->
            val slot = runCatching {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) null
                else subs?.getActiveSubscriptionInfo(telephony.getSubscriptionId(handle))?.simSlotIndex?.plus(1)
            }.getOrNull() ?: (k + 1)
            val label = runCatching { telecom.getPhoneAccount(handle)?.label?.toString() }.getOrNull()?.let(::clean) ?: "SIM $slot"
            Sim(slot, label, handle)
        }.sortedBy { it.slot }
    }

    @SuppressLint("MissingPermission")
    private fun defaultAccount(context: Context, telecom: TelecomManager): PhoneAccountHandle? =
        if (!granted(context, Manifest.permission.READ_PHONE_STATE)) null
        else runCatching { telecom.getDefaultOutgoingPhoneAccount("tel") }.getOrNull()

    /** The SIM [asked] names: its slot ("1", "sim 2", "SIM2") or words of its label ("jio"). */
    internal fun pickSim(sims: List<Sim>, asked: String): Sim? {
        val words = asked.trim().lowercase()
        Regex("^(?:sim\\s*)?(\\d)$").find(words)?.let { m -> return sims.firstOrNull { it.slot == m.groupValues[1].toInt() } }
        return sims.filter { it.label.lowercase().contains(words) }.singleOrNull()
    }

    internal fun simList(sims: List<Sim>): String =
        if (sims.isEmpty()) "The phone lists no SIMs CalmOS can read." else sims.joinToString(", ", postfix = ".") { "sim ${it.slot} (${it.label})" }

    fun searchContacts(context: Context, query: String): JSONObject {
        if (!granted(context, Manifest.permission.READ_CONTACTS)) throw LinkError.denied("Contacts are off for CalmOS")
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

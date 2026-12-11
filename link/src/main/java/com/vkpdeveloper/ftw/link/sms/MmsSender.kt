package com.vkpdeveloper.ftw.link.sms

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.util.UUID

/**
 * Sends picture and group texts. Android's MMS service sends the PDU from a
 * file this app shares with it, and stores the sent message itself because
 * Link is not the default texting app, just as it does for plain texts.
 */
object MmsSender {
    private const val TAG = "MmsSender"
    private const val DEFAULT_MAX = 300 * 1024
    private const val MAX_PARTS = 10
    const val ACTION_SENT = "com.vkpdeveloper.ftw.link.MMS_SENT"
    const val EXTRA_FILE = "file"

    private fun manager(context: Context): SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(SmsManager::class.java)
    } else {
        @Suppress("DEPRECATION")
        SmsManager.getDefault()
    }

    /** The carrier's limit for one MMS, from Android's carrier config. */
    fun maxSize(context: Context): Int = runCatching {
        manager(context).carrierConfigValues.getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, DEFAULT_MAX)
    }.getOrNull()?.takeIf { it > 0 } ?: DEFAULT_MAX

    /** Reads the parts from [data], builds the PDU and hands it to Android. Throws with a plain-words message. */
    fun send(context: Context, request: JSONObject, data: ParcelFileDescriptor?) {
        val list = request.optJSONArray("addresses")
        val addresses = (0 until (list?.length() ?: 0)).map { list!!.optString(it).trim() }.filter { it.isNotEmpty() }.distinct()
        if (addresses.isEmpty()) throw IllegalArgumentException("Add someone to send to")
        if (addresses.size > 20) throw IllegalArgumentException("Up to 20 people in a group text")
        val body = request.optString("body").trim()
        val specs = request.optJSONArray("parts")
        val attachments = ArrayList<MmsPdu.Attachment>()
        if (specs != null && specs.length() > 0) {
            val input = DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(data ?: throw IllegalArgumentException("The pictures did not arrive")))
            input.use {
                if (specs.length() > MAX_PARTS) throw IllegalArgumentException("Up to $MAX_PARTS pictures in a text")
                // Checked before any bytes are read, so a request cannot make Link hold more than one text's worth.
                val limit = maxSize(context)
                var total = 0L
                for (i in 0 until specs.length()) {
                    val size = specs.getJSONObject(i).optInt("size", -1)
                    if (size !in 1..(2 * 1024 * 1024)) throw IllegalArgumentException("A picture is too big to text")
                    total += size
                }
                if (total > limit) throw IllegalArgumentException("Too big for a picture text (${limit / 1024} KB at most)")
                for (i in 0 until specs.length()) {
                    val spec = specs.getJSONObject(i)
                    val bytes = ByteArray(spec.optInt("size"))
                    it.readFully(bytes)
                    attachments += MmsPdu.Attachment(MmsPdu.safeMime(spec.optString("mime", "application/octet-stream")), spec.optString("name", "part"), bytes)
                }
            }
        } else {
            runCatching { data?.close() }
        }
        if (body.isEmpty() && attachments.isEmpty()) throw IllegalArgumentException("Add words or a picture")
        val pdu = MmsPdu.sendRequest(addresses, body, attachments, "T" + UUID.randomUUID().toString().replace("-", "").take(16))
        val limit = maxSize(context)
        if (pdu.size > limit) throw IllegalArgumentException("Too big for a picture text (${limit / 1024} KB at most)")

        val dir = File(context.cacheDir, "mms").apply { mkdirs() }
        val file = File(dir, "send-${UUID.randomUUID()}.pdu")
        file.writeBytes(pdu)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.mms", file)
        val sent = Intent(ACTION_SENT).setClass(context, MmsSentReceiver::class.java).putExtra(EXTRA_FILE, file.name)
        // Mutable: the MMS service fills in the result extras.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(context, file.name.hashCode(), sent, flags)
        try {
            manager(context).sendMultimediaMessage(context, uri, null, null, pending)
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    /** Clears out PDUs from sends that never reported back, a day on. */
    fun sweep(context: Context) {
        val old = System.currentTimeMillis() - 24 * 60 * 60 * 1000
        File(context.cacheDir, "mms").listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
    }

    internal fun finished(context: Context, intent: Intent, resultCode: Int) {
        val name = intent.getStringExtra(EXTRA_FILE)?.takeIf { it.startsWith("send-") && '/' !in it }
        if (name != null) File(File(context.cacheDir, "mms"), name).delete()
        if (resultCode != Activity.RESULT_OK) Log.w(TAG, "MMS send failed: $resultCode")
    }
}

/** Android's MMS service says how a send went; the PDU file is no longer needed either way. */
class MmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MmsSender.ACTION_SENT) return
        MmsSender.finished(context, intent, resultCode)
        MmsSender.sweep(context)
    }
}

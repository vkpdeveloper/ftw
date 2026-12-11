package com.vkpdeveloper.ftw.link.phone

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

/**
 * Sends picture and group texts. Android's MMS service sends the PDU from a
 * file ftw shares with it, and stores the sent message itself because ftw
 * is not the default texting app, just as it does for plain texts. Full
 * build only: [MmsSentReceiver] is declared in its manifest.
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

    /**
     * Builds the PDU for [addresses], [body] and [attachments] and hands it
     * to Android. Throws IllegalArgumentException with plain words when the
     * text can't go: checked before anything is written, so one request
     * can never make ftw hold more than one text's worth.
     */
    @SuppressLint("MissingPermission")
    fun send(context: Context, addresses: List<String>, body: String, attachments: List<MmsPdu.Attachment>) {
        if (addresses.isEmpty()) throw IllegalArgumentException("Add someone to send to")
        if (addresses.size > 20) throw IllegalArgumentException("Up to 20 people in a group text")
        if (attachments.size > MAX_PARTS) throw IllegalArgumentException("Up to $MAX_PARTS pictures in a text")
        val limit = maxSize(context)
        var total = 0L
        attachments.forEach { attachment ->
            if (attachment.bytes.size !in 1..(2 * 1024 * 1024)) throw IllegalArgumentException("A picture is too big to text")
            total += attachment.bytes.size
        }
        if (total > limit) throw IllegalArgumentException("Too big for a picture text (${limit / 1024} KB at most)")
        if (body.isEmpty() && attachments.isEmpty()) throw IllegalArgumentException("Add words or a picture")
        val pdu = MmsPdu.sendRequest(addresses, body, attachments, "T" + UUID.randomUUID().toString().replace("-", "").take(16))
        if (pdu.size > limit) throw IllegalArgumentException("Too big for a picture text (${limit / 1024} KB at most)")

        val dir = File(context.cacheDir, "mms").apply { mkdirs() }
        val file = File(dir, "send-${UUID.randomUUID()}.pdu")
        file.writeBytes(pdu)
        // ftw's own FileProvider; file_paths.xml shares the cache's mms/ folder.
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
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

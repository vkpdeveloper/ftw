package com.vkpdeveloper.ftw.link

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/**
 * `clipboard` and `links`.
 *
 * Computer to phone always works: setting the clipboard is allowed from the
 * background. Phone to computer is limited by Android 10+, which only lets
 * the focused app read the clipboard, so copies reach the computer from
 * ftw's own screens, the Send to computer share target, the quick settings
 * tile and the assistant.
 */
object LinkClipboard {
    private val main = Handler(Looper.getMainLooper())
    /** The last text a computer set, so it is not sent straight back when ftw sees it. */
    @Volatile private var fromComputer: String? = null

    fun set(context: Context, text: String) {
        if (text.isEmpty()) return
        fromComputer = text
        main.post {
            val cm = context.getSystemService(ClipboardManager::class.java)
            runCatching { cm.setPrimaryClip(ClipData.newPlainText("From computer", text)) }
        }
    }

    /** ftw saw a copy while it had focus. */
    fun onLocalCopy(text: String) {
        if (!Link.hasReady || text == fromComputer) return
        send(text)
    }

    /** Sends [text] to every connected computer; how many got it. */
    fun send(text: String): Int {
        val connections = Link.readyConnections
        connections.forEach { it.send(JSONObject().put("t", "clip.set").put("text", text)) }
        return connections.size
    }

    fun sendLink(url: String): Int {
        val connections = Link.readyConnections
        connections.forEach { it.send(JSONObject().put("t", "link.open").put("url", url)) }
        return connections.size
    }

    fun openLink(context: Context, url: String) {
        val uri = Uri.parse(url.trim())
        if (uri.scheme?.lowercase() !in setOf("http", "https")) throw LinkError.failed("Only web links open")
        LinkApps.start(context, Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
    }
}

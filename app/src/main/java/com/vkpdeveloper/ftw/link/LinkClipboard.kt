package com.vkpdeveloper.ftw.link

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.vkpdeveloper.ftw.clipboard.ClipImages
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONObject
import java.io.File

/**
 * `clipboard` and `links`.
 *
 * Text goes as `clip.set`, images as a `file.offer` with `clip: true`.
 * Computer to phone always works: setting the clipboard is allowed from the
 * background. Phone to computer is limited by Android 10+, which only lets
 * the focused app read the clipboard, so copies reach the computer from
 * ftw's own screens, the Send to computer share target, the quick settings
 * tile and the assistant. Screenshots go too, see [LinkScreenshots]. Copies ftw sees go on their own only while the
 * phone's Clipboard switch is on, and only to a computer whose Share
 * clipboard switch is on.
 */
object LinkClipboard {
    private val main = Handler(Looper.getMainLooper())
    /** The last text a computer set, so it is not sent straight back when ftw sees it. */
    @Volatile private var fromComputer: String? = null

    /** The same for images, by [ClipImages] file name. */
    @Volatile private var imageFromComputer: String? = null

    /** `hello.features` name for images on the clipboard; computers without it never get one. */
    const val IMAGE_FEATURE = "clipimage"

    /** A computer lists this only while its Share clipboard switch is on. */
    private const val SHARING_FEATURE = "clipboard"

    fun set(context: Context, text: String) {
        if (text.isEmpty()) return
        fromComputer = text
        main.post {
            val cm = context.getSystemService(ClipboardManager::class.java)
            runCatching { cm.setPrimaryClip(ClipData.newPlainText("From computer", text)) }
        }
    }

    /** An image a computer sent, already stored, goes on the clipboard. */
    fun setImage(context: Context, name: String) {
        imageFromComputer = name
        main.post { runCatching { ClipImages.setClip(context, name, "From computer") } }
    }

    /** ftw saw an image copied while it had focus. */
    fun onLocalImage(context: Context, name: String) {
        if (name == imageFromComputer) return
        val sharing = sharing()
        if (sharing.isNotEmpty()) sendImage(ClipImages.file(context, name), sharing)
    }

    /** Suppress the clipboard listener while an explicit history copy is sent. */
    fun markHistoryImage(name: String) {
        imageFromComputer = name
    }

    fun sendHistoryImage(context: Context, name: String) {
        val sharing = sharing()
        if (sharing.isNotEmpty()) sendImage(ClipImages.file(context, name), sharing)
    }

    /**
     * Sends a PNG to every connected computer that takes clipboard images;
     * how many got it. Reads [png] right away, so it may be deleted after.
     * Blocking.
     */
    fun sendImage(png: File, to: List<LinkConnection> = Link.readyConnections): Int {
        val connections = to.filter { IMAGE_FEATURE in it.remoteFeatures }
        if (connections.isNotEmpty()) LinkFiles.sendClipImage(png.readBytes(), connections)
        return connections.size
    }

    /** ftw saw a copy while it had focus. */
    fun onLocalCopy(text: String) {
        if (text == fromComputer) return
        send(text, sharing())
    }

    /** Sends [text] to every connected computer; how many got it. */
    fun send(text: String, to: List<LinkConnection> = Link.readyConnections): Int {
        to.forEach { it.send(JSONObject().put("t", "clip.set").put("text", text)) }
        return to.size
    }

    /**
     * Copies go on their own only while the phone's Clipboard switch is on,
     * and only to computers sharing their clipboard; sends on purpose go to all.
     * New screenshots follow the same rule.
     */
    fun sharing(): List<LinkConnection> {
        val ready = Link.readyConnections
        if (ready.isEmpty() || !Prefs(Link.context).companionClipboard) return emptyList()
        return ready.filter { SHARING_FEATURE in it.remoteFeatures }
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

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
import java.io.FileInputStream
import java.util.concurrent.Executors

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
    private val senders = Executors.newCachedThreadPool()
    /** The last text a computer set, so it is not sent straight back when ftw sees it. */
    @Volatile private var fromComputer: String? = null

    /** The same for images, by [ClipImages] file name. */
    @Volatile private var imageFromComputer: String? = null

    /** `hello.features` name for images on the clipboard; computers without it never get one. */
    const val IMAGE_FEATURE = "clipimage"

    /** A computer that lists this takes a clipboard image as JPEG too; others only ever get PNG. */
    const val JPEG_FEATURE = "clipjpeg"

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
     * Sends a stored clipboard image to every connected computer that takes
     * clipboard images; how many got it. A JPEG goes as it is to computers
     * that take JPEG and as a PNG copy to the rest. Opens [image] right away,
     * so it may be deleted after. Blocking.
     */
    fun sendImage(image: File, to: List<LinkConnection> = Link.readyConnections): Int {
        val connections = to.filter { IMAGE_FEATURE in it.remoteFeatures }
        if (connections.isEmpty()) return 0
        if (ClipImages.isPng(image)) {
            offer(image, "image/png", connections)
            return connections.size
        }
        val (jpeg, png) = connections.partition { JPEG_FEATURE in it.remoteFeatures }
        if (jpeg.isNotEmpty()) offer(image, "image/jpeg", jpeg)
        if (png.isNotEmpty()) {
            val copy = ClipImages.pngCopy(Link.context, image)
            if (copy == null) return jpeg.size
            try {
                offer(copy, "image/png", png)
            } finally {
                // Already open for each send, so it can go now.
                copy.delete()
            }
        }
        return connections.size
    }

    /** One open stream per computer, sent in the background; the file is never read whole into memory. */
    private fun offer(file: File, mime: String, connections: List<LinkConnection>) {
        val size = file.length()
        val name = if (mime == "image/png") "Clipboard.png" else "Clipboard.jpg"
        connections.forEach { connection ->
            val input = runCatching { FileInputStream(file) }.getOrNull() ?: return@forEach
            val stream = connection.newStreamId()
            connection.send(
                JSONObject().put("t", "file.offer").put("stream", stream).put("name", name)
                    .put("size", size).put("mime", mime).put("clip", true),
            )
            senders.execute { connection.sendStream(stream, input) }
        }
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

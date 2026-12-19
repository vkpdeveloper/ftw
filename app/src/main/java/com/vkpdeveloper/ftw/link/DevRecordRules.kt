package com.vkpdeveloper.ftw.link

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Dev Mode's hand recording ([DevRecorder]) as plain rules, kept apart from
 * Android so they can be tested on their own: the video's size, its file name,
 * which recordings to keep, when CalmOS's own press of the share dialog may act,
 * and the words the phone shows.
 */
internal object DevRecordRules {
    /** The video's long side at most, in px. A smaller screen is never scaled up. */
    const val LONG_MAX = 720
    const val BITRATE = 4_000_000
    const val FPS = 30
    /** A still screen still gets a frame this often, so the video keeps its length. */
    const val REPEAT_US = 100_000L
    const val KEY_FRAME_SECONDS = 1
    /** The longest a recording runs; then it stops and saves itself. */
    const val MAX_MS = 10 * 60_000L
    /** Recordings kept; older ones are deleted when a new one is saved. */
    const val KEEP = 20
    /** Under this much free space a recording doesn't start, or stops and saves. */
    const val MIN_FREE_BYTES = 100L * 1024 * 1024
    const val STOP_FREE_BYTES = 30L * 1024 * 1024
    /** The folder under Movies. */
    const val FOLDER = "CalmOS"
    private const val MOVIES = "Movies"

    /**
     * Whether a video may go to the computer's photos and videos: only when
     * where it lives is known ([relativePath] is MediaStore's RELATIVE_PATH,
     * [dataPath] its file path) and neither puts it in Movies/CalmOS, where
     * test recordings stay. A video whose place can't be read is refused.
     */
    fun mayShareVideo(relativePath: String?, dataPath: String?): Boolean {
        val relative = relativePath?.trim()?.takeIf { it.isNotEmpty() }
        val data = dataPath?.trim()?.takeIf { it.isNotEmpty() }
        if (relative == null && data == null) return false
        if (relative != null && inRecordings("/" + relative.trim('/') + "/")) return false
        if (data != null && inRecordings(data.substringBeforeLast('/', "") + "/")) return false
        return true
    }

    private fun inRecordings(dir: String): Boolean = dir.replace('\\', '/').contains("/$MOVIES/$FOLDER/", ignoreCase = true)

    const val STORAGE_FULL = "Recording stopped: phone storage is full."
    const val NO_ROOM = "Phone storage is full. Free some space to record."
    const val ANDROID_STOPPED = "Android stopped the recording"
    const val MIRROR_BUSY = "Your phone screen is shown on a computer. Stop sharing it there first: Android records one screen at a time."
    const val RECORDING_BUSY = "The phone is recording its screen for a test. Stop the recording in its notification, then share again."
    const val SECURE_NOTE = "Screens an app keeps private, such as password fields, record as black."

    /** An even [width]×[height] with the shape of the screen and its long side at most [longMax]. */
    fun size(screenW: Int, screenH: Int, longMax: Int = LONG_MAX): Pair<Int, Int> {
        val w = if (screenW > 0) screenW else 1080
        val h = if (screenH > 0) screenH else 2400
        val long = maxOf(w, h)
        val k = if (long > longMax) longMax.toFloat() / long else 1f
        fun even(v: Float) = ((v / 2f).roundToInt() * 2).coerceAtLeast(2)
        return even(w * k) to even(h * k)
    }

    /** "Todo-2026-12-19_14-05-32.mp4": the app's name made safe for a file, then when it started. */
    fun fileName(app: String, startedAt: Long, locale: Locale = Locale.US): String {
        val safe = app.replace(Regex("[\\u0000-\\u001f/\\\\:*?\"<>|]"), "_").replace(Regex("\\s+"), " ").trim().take(60).ifEmpty { "Recording" }
        return "$safe-${SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", locale).format(Date(startedAt))}.mp4"
    }

    /** One recording as the list knows it. */
    data class Item(val id: String, val name: String, val bytes: Long, val modifiedMs: Long)

    /** Newest first. */
    fun newestFirst(items: List<Item>): List<Item> = items.sortedWith(compareByDescending<Item> { it.modifiedMs }.thenByDescending { it.name })

    /** The recordings past the newest [keep], which go. */
    fun toDelete(items: List<Item>, keep: Int = KEEP): List<Item> = newestFirst(items).drop(keep.coerceAtLeast(0))

    /**
     * Whether CalmOS's accessibility service may press Android's share dialog now: only while a
     * computer's mirror waits for it ([mirrorWaiting]), and never while a hand recording's own
     * dialog is up or a recording runs ([recordingBusy]), which the person answers themselves.
     */
    fun mayAutoPress(mirrorWaiting: Boolean, recordingBusy: Boolean): Boolean = mirrorWaiting && !recordingBusy

    /** Why a hand recording can't start now, or null when it can. */
    fun cantStart(mirrorBusy: Boolean, recording: Boolean, freeBytes: Long): String? = when {
        recording -> null
        mirrorBusy -> MIRROR_BUSY
        freeBytes in 0 until MIN_FREE_BYTES -> NO_ROOM
        else -> null
    }

    /** 0:05, 9:59, 1:02:03. */
    fun duration(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(Locale.US, h, m, s) else "%d:%02d".format(Locale.US, m, s)
    }

    /** 820 KB, 12.4 MB, 1.2 GB. */
    fun bytes(n: Long): String = when {
        n < 1024 * 1024 -> "${(n.coerceAtLeast(0) + 1023) / 1024} KB"
        n < 1024L * 1024 * 1024 -> "%.1f MB".format(Locale.US, n / (1024.0 * 1024.0))
        else -> "%.1f GB".format(Locale.US, n / (1024.0 * 1024.0 * 1024.0))
    }

    /** The saved notification's words: "Todo, 0:42, 12.4 MB." */
    fun savedText(app: String, ms: Long, size: Long): String = "$app, ${duration(ms)}, ${bytes(size)}. $SECURE_NOTE"
}

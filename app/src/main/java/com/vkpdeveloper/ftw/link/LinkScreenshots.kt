package com.vkpdeveloper.ftw.link

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.vkpdeveloper.ftw.clipboard.ClipImages
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Screenshots go to the computer's clipboard, ready to paste.
 *
 * Android tells no app in the background that a screenshot was taken, so
 * while a computer is connected ftw watches MediaStore for a new image in a
 * Screenshots folder, which needs photo access. These go on their own like
 * any copy: only while the phone's Clipboard switch is on, and only to
 * computers sharing their clipboard. The connection notification's "Send
 * screenshot" sends the latest one to every computer on purpose, and a
 * computer that took one with `system.run` gets that one too ([expect]).
 */
object LinkScreenshots {
    /** Only screenshots this new go on their own, so a late or repeated change never sends an old one. */
    private const val FRESH_SECONDS = 20

    /** Most screenshots one look sends, so files restored to a Screenshots folder don't flood the computer's clipboard. */
    private const val MAX_AT_ONCE = 3

    /** A MediaStore row: its id and when it was added, in seconds. */
    internal data class Shot(val id: Long, val added: Long)

    private var observer: ContentObserver? = null
    private var looking: Job? = null
    private val sending = Mutex()

    /**
     * MediaStore ids of the screenshots sent on their own, or passed over by
     * [due]; one screenshot fires several changes. Not just the highest id: a
     * screenshot saved slowly shows up after a later one was sent.
     */
    private val sent = HashSet<Long>()

    /** Until when, in seconds, no computer was sharing its clipboard. */
    @Volatile private var unsharedUntil = 0L

    /** Computers that asked the phone for a screenshot, until when they still want the next one. */
    private val expecting = ConcurrentHashMap<LinkConnection, Long>()
    private const val EXPECT_MS = 15_000L

    /** [connection] gets the next screenshot as a clipboard image, even while the phone's Clipboard switch is off. */
    fun expect(connection: LinkConnection) {
        expecting[connection] = System.currentTimeMillis() + EXPECT_MS
    }

    @Synchronized
    fun start(context: Context) {
        if (observer != null) return
        val app = context.applicationContext
        // Changes that come during a look share the one look after it.
        val changes = Channel<Unit>(Channel.CONFLATED)
        val watcher = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                changes.trySend(Unit)
            }
        }
        unsharedUntil = System.currentTimeMillis() / 1000
        looking = Link.scope.launch { for (change in changes) onChanged(app) }
        runCatching { app.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, watcher) }
        observer = watcher
    }

    @Synchronized
    fun stop(context: Context) {
        observer?.let { context.applicationContext.contentResolver.unregisterContentObserver(it) }
        observer = null
        looking?.cancel()
        looking = null
        expecting.clear()
    }

    /** Sends the latest screenshot to every connected computer; how many got it, or null when there is none. Blocking. */
    fun sendLatest(context: Context): Int? {
        val shot = newest(context, since = null, max = 1).firstOrNull() ?: return null
        return send(context, shot, Link.readyConnections)
    }

    private suspend fun onChanged(app: Context) = sending.withLock {
        val now = System.currentTimeMillis()
        expecting.entries.removeAll { it.value < now || it.key.closed }
        val asked = expecting.keys.toList()
        val sharing = LinkClipboard.sharing()
        if (sharing.isEmpty()) unsharedUntil = now / 1000
        val to = (sharing + asked).distinct()
        if (to.isEmpty()) return@withLock
        val fresh = newest(app, since = now / 1000 - FRESH_SECONDS)
        for (shot in due(fresh, sent, unsharedUntil)) {
            // A computer that asked for one screenshot gets the newest, not the ones before it.
            val isNewest = shot == fresh.first()
            // A screenshot still being written fails to read; a later change retries it.
            if (send(app, shot, if (isNewest) to else sharing) != null) {
                sent += shot.id
                if (isNewest) asked.forEach { expecting.remove(it) }
            }
        }
    }

    /**
     * Which of [fresh], newest first, still go, oldest first so the newest is
     * sent last. Ones from before [unsharedUntil] were not taken to be shared,
     * so they stay on the phone unless they are the newest. Past [MAX_AT_ONCE]
     * the older ones are added to [sent], so they never go later either.
     */
    internal fun due(fresh: List<Shot>, sent: MutableSet<Long>, unsharedUntil: Long): List<Shot> {
        val unsent = fresh.filterIndexed { index, shot -> shot.id !in sent && (index == 0 || shot.added > unsharedUntil) }
        unsent.drop(MAX_AT_ONCE).mapTo(sent) { it.id }
        return unsent.take(MAX_AT_ONCE).asReversed()
    }

    /** Null when the image could not be read. */
    private fun send(context: Context, shot: Shot, to: List<LinkConnection>): Int? {
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, shot.id)
        val prepared = ClipImages.prepare(context, uri) ?: return null
        return try {
            LinkClipboard.sendImage(prepared.file, to)
        } finally {
            prepared.file.delete()
        }
    }

    /** The images in a Screenshots folder, newest first, added from [since] seconds on when set. */
    private fun newest(context: Context, since: Long?, max: Int = Int.MAX_VALUE): List<Shot> {
        if (!PermissionStatus.isPhotosGranted(context)) return emptyList()
        // RELATIVE_PATH is Android 10+; before that the file path says where it lives.
        val folder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.MediaColumns.DATA} LIKE ?"
        }
        val selection = buildList {
            add(folder)
            if (since != null) add("${MediaStore.MediaColumns.DATE_ADDED} >= ?")
        }.joinToString(" AND ")
        val args = listOfNotNull("%Screenshots%", since?.toString()).toTypedArray()
        val order = "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC"
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED)
        return runCatching {
            context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns, selection, args, order)?.use { cursor ->
                buildList { while (size < max && cursor.moveToNext()) add(Shot(cursor.getLong(0), cursor.getLong(1))) }
            }
        }.getOrNull().orEmpty()
    }
}

package com.vkpdeveloper.ftw.link

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import androidx.core.os.BundleCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.helper.DeepModeManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale

/**
 * The richer half of `notifications`: pictures, sender photos, the
 * conversation a notification belongs to, what each button does, quick
 * replies, and opening a notification on the phone from a computer.
 *
 * [enrich] only adds optional fields to what [LinkNotifications] already
 * sends, so older computers see the same notification as before. Pictures
 * never travel inside `notif.posted`: it names them by id, and a computer
 * asks for each with `notif.image` while the notification is still the one
 * it was told about.
 */
object LinkRichNotifications {
    private const val TAG = "LinkRichNotifications"
    private const val PICTURE_PX = 720
    private const val AVATAR_PX = 128
    /** Under the protocol's 64 KB for an image inside a reply. */
    private const val MAX_BYTES = 60_000
    private const val KEEP = 60
    /** Encoded pictures kept on the phone, at most 60 KB each. */
    private const val KEEP_ENCODED = 24
    private const val MESSAGES = 10
    private const val REPLIES = 3
    private const val REPLY_CHARS = 60
    private const val OPEN_CHANNEL = "link_open"
    private const val OPEN_NOTIFICATION = 0x11_4F

    /** The requests this file answers; [LinkHandlers] routes them here. */
    val REQUESTS = setOf("notif.open", "notif.image")

    private var service = WeakReference<NotificationListenerService>(null)

    /**
     * The keys computers were last told about, with when each was posted. The
     * oldest go first; a computer asking for one of those gets `not_found`.
     * Only the key and time are kept: holding the notifications themselves
     * would keep every big picture they carry in memory.
     */
    private val sent = object : LinkedHashMap<String, Long>(KEEP, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > KEEP
    }

    /**
     * Pictures already encoded, by notification key and image id and by what
     * the picture looks like, so asking again (another computer, a re-post
     * with the same photo) skips encoding it anew.
     */
    private val encoded = object : LinkedHashMap<String, ByteArray>(KEEP_ENCODED, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > KEEP_ENCODED
    }

    /** Adds the rich fields to [json], a `notif.posted` body. Anything that fails is left out, never the notification. */
    fun enrich(context: Context, sbn: StatusBarNotification, json: JSONObject): JSONObject {
        if (context is NotificationListenerService) service = WeakReference(context)
        runCatching { addRich(context, sbn, json) }.onFailure { Log.w(TAG, "Rich fields failed for ${sbn.packageName}", it) }
        return json
    }

    private fun addRich(context: Context, sbn: StatusBarNotification, json: JSONObject) {
        val n = sbn.notification ?: return
        val extras = n.extras ?: Bundle()
        synchronized(sent) { sent[sbn.key] = sbn.postTime }
        val stamp = sbn.postTime

        json.put("canOpen", n.contentIntent != null || shortcutId(n) != null || launchable(context, sbn.packageName))
        text(extras, Notification.EXTRA_SUB_TEXT)?.let { json.put("subText", it) }
        n.category?.let { json.put("category", it) }
        if (n.color != Notification.COLOR_DEFAULT) json.put("color", String.format(Locale.ROOT, "#%06X", n.color and 0xFFFFFF))
        if (hasPicture(extras)) json.put("picture", imageId(stamp, PART_PICTURE))
        if (largeIcon(n) != null) json.put("avatar", imageId(stamp, PART_AVATAR))
        progress(extras)?.let { json.put("progress", it) }

        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        if (style != null) {
            json.put("conversation", conversation(n, sbn.key, style))
            json.put("messages", messages(style, stamp))
        }

        semantics(n, json.optJSONArray("actions"))
        replies(n, sbn.key).takeIf { it.isNotEmpty() }?.let { json.put("replies", JSONArray(it)) }
    }

    internal fun conversation(n: Notification, key: String, style: NotificationCompat.MessagingStyle): JSONObject {
        val title = style.conversationTitle?.toString()?.takeIf { it.isNotBlank() }
        return JSONObject()
            .put("id", shortcutId(n) ?: title ?: key)
            .put("group", style.isGroupConversation)
            .apply { title?.let { put("title", it) } }
    }

    /** Whether [person] is the phone's owner, whom apps also name by leaving the sender out. */
    internal fun isMe(style: NotificationCompat.MessagingStyle, person: Person?): Boolean =
        person == null || (person.key != null && person.key == style.user.key)

    /**
     * The same rows `messages` always had, with who sent each (`me` for the
     * phone's owner), a sender photo and a picture where the app gave one.
     * Each sender's photo has one id, shared by their rows and kept across
     * re-posts, so a computer asks for it once.
     */
    private fun messages(style: NotificationCompat.MessagingStyle, stamp: Long): JSONArray {
        val all = style.messages
        val offset = (all.size - MESSAGES).coerceAtLeast(0)
        val rows = JSONArray()
        all.drop(offset).forEachIndexed { i, message ->
            val index = offset + i
            val person = message.person
            val me = isMe(style, person)
            val sender = senderName(style, person)
            val row = JSONObject()
                .put("sender", sender)
                .put("text", message.text?.toString().orEmpty())
                .put("time", message.timestamp)
                .put("me", me)
            if (person != null && person.icon != null) row.put("avatar", senderPhotoId(senderOf(person, sender)))
            if (message.dataMimeType?.startsWith("image/") == true && message.dataUri != null) {
                row.put("picture", imageId(stamp, "m$index.$MESSAGE_PICTURE"))
            }
            rows.put(row)
        }
        return rows
    }

    /** Says what each forwarded button does, where the app said so, so computers can show it plainly. */
    private fun semantics(n: Notification, actions: JSONArray?) {
        if (actions == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val all = n.actions.orEmpty()
        for (i in 0 until actions.length()) {
            val item = actions.optJSONObject(i) ?: continue
            val action = all.getOrNull(item.optString("id").toIntOrNull() ?: continue) ?: continue
            semanticName(action.semanticAction)?.let { item.put("semantic", it) }
        }
    }

    /** Ready-made replies: the app's own choices first, then Android's suggestions. */
    private fun replies(n: Notification, key: String): List<String> {
        val replyAction = n.actions.orEmpty().firstOrNull { a -> a.remoteInputs.orEmpty().any { it.allowFreeFormInput } } ?: return emptyList()
        val found = linkedSetOf<String>()
        replyAction.remoteInputs.orEmpty().forEach { input -> input.choices.orEmpty().forEach { found += it.toString() } }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val listener = service.get()
            if (listener != null) {
                val ranking = NotificationListenerService.Ranking()
                if (runCatching { listener.currentRanking.getRanking(key, ranking) }.getOrDefault(false)) {
                    ranking.smartReplies.orEmpty().forEach { found += it.toString() }
                }
            }
        }
        return found.map { it.trim() }.filter { it.isNotEmpty() && it.length <= REPLY_CHARS }.distinct().take(REPLIES)
    }

    private fun progress(extras: Bundle): JSONObject? {
        val max = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val indeterminate = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        if (max <= 0 && !indeterminate) return null
        return JSONObject()
            .put("value", extras.getInt(Notification.EXTRA_PROGRESS, 0).coerceIn(0, max.coerceAtLeast(0)))
            .put("max", max)
            .put("indeterminate", indeterminate)
    }

    // ---- notif.open ------------------------------------------------------

    /**
     * Opens [key] on the phone as a tap in the shade would: the app's own
     * target first, then its conversation shortcut, then the app itself. A
     * notification that goes away when tapped goes away here too.
     *
     * Android 10+ silently drops activity starts from an app that is out of
     * sight, and `send` still reports success. So when this launcher is not
     * on screen (or, before Android 15, allowed to draw over apps), the phone
     * instead shows a "Tap to open" notification, since a tap may always open.
     */
    fun open(context: Context, key: String) {
        val sbn = remembered(context, key)
        val pkg = sbn.packageName
        if (DeepModeManager.isActive(context) && DeepModeManager.isBlockedApp(pkg)) throw LinkError.denied("Deep mode is on")
        val n = sbn.notification
        if (!canStartActivities(context)) {
            askToOpen(context, pkg, n.contentIntent ?: launchIntent(context, pkg) ?: throw LinkError.notFound("That app cannot be opened"))
            return
        }
        val opened = n.contentIntent?.let { send(context, it) } == true || startShortcut(context, pkg, shortcutId(n))
        if (!opened) LinkApps.open(context, pkg, null)
        if (n.flags and Notification.FLAG_AUTO_CANCEL != 0) LinkNotifications.dismiss(key)
    }

    /** The phone is in someone's pocket or on the desk, so the app's target may open from the background. */
    @Suppress("DEPRECATION")
    private fun send(context: Context, intent: PendingIntent): Boolean = runCatching {
        val options = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ActivityOptions.makeBasic()
                .apply { setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED) }
                .toBundle()
        } else {
            null
        }
        intent.send(context, 0, null, null, null, null, options)
        true
    }.getOrDefault(false)

    private fun canStartActivities(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        // From Android 15, drawing over apps only counts while an overlay is actually showing.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM && Settings.canDrawOverlays(context)) return true
        val me = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
        return me.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun launchIntent(context: Context, pkg: String): PendingIntent? {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return null
        return PendingIntent.getActivity(context, pkg.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun askToOpen(context: Context, pkg: String, target: PendingIntent) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(OPEN_CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(OPEN_CHANNEL, "Open from computer", NotificationManager.IMPORTANCE_HIGH))
        }
        val notification = NotificationCompat.Builder(context, OPEN_CHANNEL)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle("Tap to open ${LinkNotifications.label(context, pkg)}")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(target)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build()
        runCatching { nm.notify(OPEN_NOTIFICATION, notification) }
    }

    private fun startShortcut(context: Context, pkg: String, shortcutId: String?): Boolean {
        if (shortcutId == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return runCatching {
            val launcher = context.getSystemService(LauncherApps::class.java)
            if (!launcher.hasShortcutHostPermission()) return false
            launcher.startShortcut(pkg, shortcutId, null, null, Process.myUserHandle())
            true
        }.getOrDefault(false)
    }

    private fun shortcutId(n: Notification): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.shortcutId?.takeIf { it.isNotBlank() } else null

    private fun launchable(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)

    // ---- notif.image -----------------------------------------------------

    /** One picture named in `notif.posted`: JPEG (or PNG for small photos), base64, under 64 KB. */
    fun image(context: Context, key: String, imageId: String): JSONObject {
        val sbn = remembered(context, key)
        val n = sbn.notification
        val pkg = sbn.packageName
        val avatar: Boolean
        val make: () -> Bitmap?
        if (isSenderPhotoId(imageId)) {
            val icon = senderIcon(n, imageId) ?: throw LinkError.notFound("The app did not share that picture")
            avatar = true
            make = { iconBitmap(context, pkg, icon, AVATAR_PX) }
        } else {
            val (stamp, part) = parseImageId(imageId) ?: throw LinkError.notFound("No such picture")
            if (stamp != sbn.postTime) throw LinkError.notFound("That notification changed")
            avatar = part == PART_AVATAR || part.endsWith(".$MESSAGE_AVATAR")
            val max = if (avatar) AVATAR_PX else PICTURE_PX
            make = {
                when {
                    part == PART_PICTURE -> picture(context, pkg, n.extras ?: Bundle(), max)
                    part == PART_AVATAR -> largeIcon(n)?.let { iconBitmap(context, pkg, it, max) }
                    else -> messagePart(context, pkg, n, part, max)
                }
            }
        }
        val named = "$key\n$imageId"
        val bytes = synchronized(encoded) { encoded[named] } ?: run {
            val bitmap = make() ?: throw LinkError.notFound("The app did not share that picture")
            val looks = fingerprint(bitmap, avatar)
            val same = looks?.let { synchronized(encoded) { encoded[it] } }
            same ?: encode(bitmap, preferPng = avatar).also { fresh ->
                if (looks != null) synchronized(encoded) { encoded[looks] = fresh }
            }
        }
        synchronized(encoded) { encoded[named] = bytes }
        return JSONObject().put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
    }

    /** The photo of the sender [imageId] names, while one of the notification's messages is still theirs. */
    private fun senderIcon(n: Notification, imageId: String): IconCompat? {
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) ?: return null
        for (message in style.messages.asReversed()) {
            val person = message.person ?: continue
            val icon = person.icon ?: continue
            if (senderPhotoId(senderOf(person, senderName(style, person))) == imageId) return icon
        }
        return null
    }

    internal fun senderName(style: NotificationCompat.MessagingStyle, person: Person?): String =
        person?.name?.toString() ?: style.user.name?.toString()?.takeIf { it.isNotBlank() } ?: "You"

    /** Who sent it, and the file their photo comes from where the app named one, so a new photo gets a new id. */
    private fun senderOf(person: Person, sender: String): String {
        val file = runCatching {
            val icon = person.icon ?: return@runCatching ""
            if (icon.type == IconCompat.TYPE_URI || icon.type == IconCompat.TYPE_URI_ADAPTIVE_BITMAP) icon.uri.toString() else ""
        }.getOrDefault("")
        return "${person.key ?: person.uri ?: sender}\n$file"
    }

    /** What [bitmap] looks like, as a cache key; null where its pixels can't be read (a hardware bitmap). */
    private fun fingerprint(bitmap: Bitmap, png: Boolean): String? = runCatching {
        val pixels = ByteBuffer.allocate(bitmap.byteCount)
        bitmap.copyPixelsToBuffer(pixels)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("${bitmap.width}x${bitmap.height} ${bitmap.config} $png".toByteArray())
        digest.update(pixels.array())
        "#" + hex(digest.digest())
    }.getOrNull()

    private fun messagePart(context: Context, pkg: String, n: Notification, part: String, max: Int): Bitmap? {
        val match = MESSAGE_PART.matchEntire(part) ?: return null
        val index = match.groupValues[1].toInt()
        val message = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)?.messages?.getOrNull(index) ?: return null
        return when (match.groupValues[2]) {
            MESSAGE_AVATAR -> message.person?.icon?.let { iconBitmap(context, pkg, it, max) }
            else -> message.dataUri?.takeIf { ownedBy(context, it, pkg) }?.let { decode(context, it, max) }
        }
    }

    private fun hasPicture(extras: Bundle): Boolean =
        extras.containsKey(Notification.EXTRA_PICTURE) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && extras.containsKey(Notification.EXTRA_PICTURE_ICON))

    private fun picture(context: Context, pkg: String, extras: Bundle, max: Int): Bitmap? {
        BundleCompat.getParcelable(extras, Notification.EXTRA_PICTURE, Bitmap::class.java)?.let { return scale(it, max) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BundleCompat.getParcelable(extras, Notification.EXTRA_PICTURE_ICON, Icon::class.java)?.let { return iconBitmap(context, pkg, it, max) }
        }
        return null
    }

    /**
     * An icon the app put on its notification. One that points at a file is
     * read only from the app's own provider and decoded at [max], never with
     * this app's own wider access, and never whole into memory.
     */
    private fun iconBitmap(context: Context, pkg: String, icon: Icon, max: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val type = icon.type
            if (type == Icon.TYPE_URI || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && type == Icon.TYPE_URI_ADAPTIVE_BITMAP)) {
                return icon.uri.takeIf { ownedBy(context, it, pkg) }?.let { decode(context, it, max) }
            }
        }
        return draw(icon.loadDrawable(context), max)
    }

    private fun iconBitmap(context: Context, pkg: String, icon: IconCompat, max: Int): Bitmap? {
        val type = runCatching { icon.type }.getOrNull()
        if (type == IconCompat.TYPE_URI || type == IconCompat.TYPE_URI_ADAPTIVE_BITMAP) {
            return runCatching { icon.uri }.getOrNull()?.takeIf { ownedBy(context, it, pkg) }?.let { decode(context, it, max) }
        }
        return draw(icon.loadDrawable(context), max)
    }

    /**
     * Whether [uri] is served by [pkg]'s own content provider. Anything else
     * (file://, another app's provider, this app's own) would be read with
     * this app's permissions on behalf of whatever app posted it.
     */
    @Suppress("DEPRECATION")
    private fun ownedBy(context: Context, uri: Uri, pkg: String): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        val authority = uri.authority ?: return false
        val provider = runCatching { context.packageManager.resolveContentProvider(authority, 0) }.getOrNull() ?: return false
        return provider.packageName == pkg && pkg != context.packageName
    }

    private fun largeIcon(n: Notification): Icon? = runCatching { n.getLargeIcon() }.getOrNull()

    /**
     * The notification behind [key] as it is now, only while computers were
     * told about it and may still reach it: still in the shade, and its app
     * neither turned off since nor held back by deep mode or Do Not Disturb.
     */
    private fun remembered(context: Context, key: String): StatusBarNotification {
        val told = synchronized(sent) { sent.containsKey(key) }
        return LinkNotifications.reachable(context, key)?.takeIf { told }
            ?: throw LinkError.notFound("That notification is gone")
    }

    private fun decode(context: Context, uri: Uri, max: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= max || bounds.outHeight / (sample * 2) >= max) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }?.let { scale(it, max) }
    }.getOrNull()

    private fun draw(drawable: Drawable?, max: Int): Bitmap? {
        drawable ?: return null
        if (drawable is BitmapDrawable && drawable.bitmap != null) return scale(drawable.bitmap, max)
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: max
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: max
        val ratio = minOf(1f, max.toFloat() / maxOf(width, height))
        val bitmap = Bitmap.createBitmap((width * ratio).toInt().coerceAtLeast(1), (height * ratio).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, bitmap.width, bitmap.height)
        drawable.draw(Canvas(bitmap))
        return bitmap
    }

    private fun scale(bitmap: Bitmap, max: Int): Bitmap {
        val long = maxOf(bitmap.width, bitmap.height)
        if (long <= max) return bitmap
        val ratio = max.toFloat() / long
        return Bitmap.createScaledBitmap(bitmap, (bitmap.width * ratio).toInt().coerceAtLeast(1), (bitmap.height * ratio).toInt().coerceAtLeast(1), true)
    }

    /** PNG when it fits (photos keep their round edges), else JPEG, stepping quality and then size down until it fits. */
    private fun encode(source: Bitmap, preferPng: Boolean): ByteArray {
        if (preferPng) {
            val png = ByteArrayOutputStream().also { source.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            if (png.size <= MAX_BYTES) return png
        }
        var bitmap = source
        while (true) {
            for (quality in intArrayOf(85, 75, 65, 55)) {
                val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
                if (jpeg.size <= MAX_BYTES) return jpeg
            }
            if (maxOf(bitmap.width, bitmap.height) <= 64) throw LinkError.failed("That picture is too big to send")
            bitmap = scale(bitmap, (maxOf(bitmap.width, bitmap.height) * 3) / 4)
        }
    }

    private fun text(extras: Bundle, key: String): String? = extras.getCharSequence(key)?.toString()?.takeIf { it.isNotBlank() }

    // ---- ids and names (plain Kotlin, unit tested) -----------------------

    internal const val PART_PICTURE = "picture"
    internal const val PART_AVATAR = "avatar"
    internal const val MESSAGE_AVATAR = "a"
    internal const val MESSAGE_PICTURE = "p"
    private val MESSAGE_PART = Regex("""m(\d{1,4})\.([ap])""")

    /** `<postTime>.<part>`: a new post of the same notification names its pictures anew. */
    internal fun imageId(stamp: Long, part: String) = "$stamp.$part"

    private val SENDER_PHOTO = Regex("""s[0-9a-f]{16}\.a""")

    /** `s<hash>.a`: a sender's photo keeps its id while the sender stays the same, so a re-post names it again. */
    internal fun senderPhotoId(sender: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(sender.toByteArray())
        return "s${hex(digest).take(16)}.$MESSAGE_AVATAR"
    }

    internal fun isSenderPhotoId(id: String) = SENDER_PHOTO.matches(id)

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { String.format(Locale.ROOT, "%02x", it) }

    internal fun parseImageId(id: String): Pair<Long, String>? {
        val stamp = id.substringBefore('.', "").toLongOrNull() ?: return null
        val part = id.substringAfter('.', "")
        val known = part == PART_PICTURE || part == PART_AVATAR || MESSAGE_PART.matches(part)
        return if (known) stamp to part else null
    }

    /** `Notification.Action.SEMANTIC_ACTION_*` as protocol names; null for none or an unknown one. */
    internal fun semanticName(semantic: Int): String? = when (semantic) {
        1 -> "reply"
        2 -> "mark_read"
        3 -> "mark_unread"
        4 -> "delete"
        5 -> "archive"
        6 -> "mute"
        7 -> "unmute"
        8 -> "thumbs_up"
        9 -> "thumbs_down"
        10 -> "call"
        11 -> "mark_conversation_as_priority"
        12 -> "conversation_is_phishing"
        else -> null
    }
}

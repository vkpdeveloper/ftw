package com.vkpdeveloper.ftw.link

import android.content.Context
import android.util.Log
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.phone.FileSearch
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Every message a computer sends after the session starts, except the
 * session and stream messages [LinkConnection] handles itself. Requests run
 * off the reader thread and answer with `ok` or `err`; events get no reply.
 */
object LinkHandlers {
    private const val TAG = "LinkHandlers"

    /** False for a type this phone does not know. */
    fun handle(context: Context, connection: LinkConnection, type: String, message: JSONObject): Boolean {
        val app = context.applicationContext
        // Events
        when (type) {
            // Answers to the phone's own requests (the remote's).
            "ok", "err" -> {
                LinkRequests.onReply(connection, message)
                return true
            }
            "notif.dismiss" -> {
                if (LinkFeatures.notifications(app)) LinkNotifications.dismiss(message.optString("key"))
                return true
            }
            "clip.set" -> {
                LinkClipboard.set(app, message.optString("text"))
                return true
            }
            "link.open" -> {
                runCatching { LinkClipboard.openLink(app, message.optString("url")) }
                return true
            }
            "screen.stop" -> {
                ScreenMirror.stopFor(app, connection)
                return true
            }
            "camera.stop" -> {
                LinkCamera.stopFor(app, connection, liveOnly = true)
                return true
            }
            // A touch as it happens: its parts play here, on the reader thread, in the order they came.
            // Its press carries an id and is answered; its moves and release are events.
            "control.touch" -> {
                LinkControl.touch(app, connection, message, if (message.has("id")) message.optInt("id") else null)
                return true
            }
            // A pinch as it happens, the same way, with two fingers.
            "control.pinch" -> {
                LinkPinch.pinch(app, connection, message, if (message.has("id")) message.optInt("id") else null)
                return true
            }
            PhoneMic.STOP -> {
                PhoneMic.onComputerStop(connection)
                return true
            }
            PhoneHeadset.STOP -> {
                PhoneHeadset.onComputerStop(connection)
                return true
            }
            LinkUnlock.RESULT -> {
                LinkUnlock.result(app, connection, message)
                return true
            }
        }
        val id = if (message.has("id")) message.optInt("id") else return type in requests
        if (type !in requests) {
            connection.replyError(id, LinkError.unsupported("This phone does not know $type"))
            return false
        }
        // These answer on their own, later.
        when (type) {
            "assistant.ask" -> return true.also { LinkChats.ask(app, connection, id, message) }
            "chats.list" -> return true.also { LinkChats.list(app, connection, id, message) }
            "chats.get" -> return true.also { LinkChats.get(app, connection, id, message.optString("chatId")) }
            "chats.send" -> return true.also { LinkChats.send(app, connection, id, message) }
            "mms.send" -> return true.also { LinkMms.send(app, connection, id, message) }
        }
        Link.scope.launch {
            try {
                val data = request(app, connection, id, type, message) ?: return@launch
                connection.reply(id, LinkSame.reply(connection.remoteFeatures, type, message, data))
            } catch (e: LinkError) {
                connection.replyError(id, e)
            } catch (e: SecurityException) {
                connection.replyError(id, LinkError.denied(e.message ?: "Android said no"))
            } catch (e: Exception) {
                Log.w(TAG, "$type failed", e)
                connection.replyError(id, LinkError.failed(e.message ?: "Something went wrong"))
            }
        }
        return true
    }

    /** The reply data, or null when the handler replies itself. */
    private suspend fun request(context: Context, connection: LinkConnection, id: Int, type: String, m: JSONObject): JSONObject? {
        val ok = JSONObject()
        return when (type) {
            "notif.list" -> {
                requireNotifications(context)
                LinkNotifications.list(context)
            }
            LinkNotifHistory.REQUEST -> {
                requireNotifications(context)
                LinkNotifHistory.answer(context, connection.fingerprint, m)
            }
            "notif.reply" -> {
                requireNotifications(context)
                LinkNotifications.reply(m.optString("key"), m.optString("text"))
                ok
            }
            "notif.action" -> {
                requireNotifications(context)
                LinkNotifications.action(m.optString("key"), m.optString("actionId"))
                ok
            }
            "notif.open" -> {
                requireNotifications(context)
                ok.also { LinkRichNotifications.open(context, m.optString("key")) }
            }
            "notif.image" -> {
                requireNotifications(context)
                LinkRichNotifications.image(context, m.optString("key"), m.optString("imageId"))
            }
            "app.icon" -> LinkNotifications.icon(context, m.optString("pkg"))

            "sms.threads" -> LinkSms.threads(context, m.optInt("limit", 50).coerceIn(1, 200))
            "sms.messages" -> LinkSms.messages(context, m.optLong("threadId"), m.optLong("before", 0), m.optInt("limit", 50).coerceIn(1, 200))
            "sms.send" -> {
                LinkSms.send(context, m.optString("address"), m.optString("body"))
                ok
            }
            "sms.read" -> SmsReadSync.markRead(context, m.optLong("threadId"))

            "call.answer" -> ok.also { LinkCalls.answer(context) }
            "call.decline" -> ok.also { LinkCalls.decline(context) }
            "call.dial" -> LinkCalls.dial(context, m.optString("number"), m.optString("sim"))
            "contacts.search" -> LinkCalls.searchContacts(context, m.optString("q"))
            "contacts.list" -> LinkContacts.list(context, m.opt("rev") as? String)
            "calllog.list" -> LinkCallLog.list(context, m.optLong("before", 0), m.optInt("limit", 100).coerceIn(1, 500), m.optLong("after", 0))
            "sms.thumb" -> LinkMms.thumb(context, m.optString("partId"))
            "sms.part" -> null.also { LinkMms.part(context, connection, id, m.optString("partId")) }

            "photos.recent" -> LinkFiles.recent(
                context,
                m.optInt("limit", 50),
                m.optLong("before").takeIf { it > 0 },
                videos = LinkFeatures.VIDEOS in connection.remoteFeatures,
            )
            "photos.thumb" -> LinkFiles.thumb(context, m.optString("photoId"))
            "photos.get" -> null.also {
                LinkFiles.get(context, connection, id, m.optString("photoId"), m.optLong("offset"), m.optLong("length").takeIf { it > 0 })
            }
            "chats.thumb" -> LinkChats.thumb(context, m.optString("attachmentId"))
            "chats.file" -> null.also { LinkChats.file(context, connection, id, m.optString("attachmentId")) }

            "files.roots" -> LinkPhoneFiles.roots(context)
            "files.list" -> LinkPhoneFiles.list(context, m.optString("path"))
            "files.stat" -> LinkPhoneFiles.stat(context, m.optString("path"))
            "files.search" -> LinkPhoneFiles.search(context, m.optString("q"), m.optInt("limit", FileSearch.DEFAULT_LIMIT))
            "files.get" -> null.also {
                LinkPhoneFiles.get(context, connection, id, m.optString("path"), m.optLong("offset"), m.optLong("length").takeIf { it > 0 })
            }
            "files.mkdir" -> LinkPhoneFiles.mkdir(context, m.optString("path"), m.optString("name"))
            "files.rename" -> LinkPhoneFiles.rename(context, m.optString("path"), m.optString("name"))
            "files.delete" -> {
                val paths = m.optJSONArray("paths") ?: throw LinkError.failed("Nothing to delete")
                LinkPhoneFiles.delete(context, (0 until paths.length()).map { paths.optString(it) })
            }
            "files.move" -> LinkPhoneFiles.move(context, strings(m, "paths") ?: throw LinkError.failed("Nothing to move"), m.optString("to"))
            "files.thumb" -> LinkPhoneFiles.thumb(context, m.optString("path"))
            "files.recent" -> LinkPhoneFiles.recent(context, m.optInt("limit", FileSearch.MAX_LIMIT))
            "files.usage" -> LinkPhoneFiles.usage(context, m.optString("path"))
            "files.trash" -> LinkPhoneFiles.trash(context, strings(m, "paths") ?: throw LinkError.failed("Nothing to delete"))
            "files.replace" -> LinkPhoneFiles.replace(context, m.optString("path"), m.optString("name"))
            "files.trashed" -> LinkPhoneFiles.trashed(context)
            "files.restore" -> LinkPhoneFiles.restore(context, strings(m, "ids") ?: throw LinkError.failed("Nothing to put back"))
            // Without ids it empties the whole Trash, so a list that came malformed must not read as none.
            "files.trashEmpty" -> LinkPhoneFiles.emptyTrash(context, if (m.has("ids")) strings(m, "ids") ?: emptyList() else null)

            "device.status" -> LinkDevice.status(context).apply { remove("t") }
            "ringer.set" -> ok.also { LinkDevice.setRinger(context, m.optString("mode")) }
            "dnd.set" -> ok.also { LinkDevice.setDnd(context, m.optBoolean("on")) }
            "device.volume" -> LinkDevice.volume(context, m.optInt("step", 0), if (m.has("level")) m.optInt("level") else null)
            "find.ring" -> ok.also { LinkDevice.ring(context, m.optBoolean("on"), connection.peerName) }
            PhoneWake.REQUEST -> {
                // Turning the screen on from the computer in control holds it on again, as input does.
                LinkControl.heard(connection)
                PhoneWake.wake(context)
            }
            "device.glance" -> LinkGlance.read(context, connection)
            "system.run" -> LinkSystem.run(context, connection, m)
            "clock.set" -> LinkSystem.clock(context, m)
            "media.control" -> ok.also { LinkMedia.control(context, m.optString("action")) }
            "proximity.key" -> LinkProximity.keyReply(context)
            "apps.list" -> LinkApps.list(context)
            "app.open" -> ok.also { LinkApps.open(context, m.optString("pkg"), m.optString("shortcutId").ifBlank { null }) }
            "app.shortcuts" -> LinkApps.shortcuts(context, m.optString("pkg"))

            "deep.state" -> LinkCalm.deepState(context).apply { remove("t") }
            "deep.start" -> {
                LinkCalm.deepStart(context, m.optString("goal"), m.optInt("minutes"))
                LinkCalm.deepState(context).apply { remove("t") }
            }
            "deep.end" -> {
                LinkCalm.deepEnd(context)
                LinkCalm.deepState(context).apply { remove("t") }
            }
            "profile.set" -> {
                LinkCalm.profileSet(context, m.optString("profileId"))
                LinkCalm.profileState(context).apply { remove("t") }
            }
            "sync.list" -> JSONObject().put("items", LinkCalm.list(context, m.optString("kind"), m.optJSONObject("known")))
            "sync.upsert" -> JSONObject().put("item", LinkCalm.upsert(context, m.optString("kind"), m.optJSONObject("item") ?: JSONObject()))
            "sync.delete" -> ok.also {
                LinkCalm.delete(context, m.optString("kind"), m.optString("itemId"), m.optString("date"))
            }
            "screentime.days" -> LinkCalm.screenTime(context, m.optInt("days", 1))

            "screen.start" -> null.also {
                val lowLatency = m.optBoolean(LowLatencyEncoder.PARAM)
                val tests = MirrorTests.Switches(m.optBoolean(MirrorTests.FRAME_RATE), m.optBoolean(MirrorTests.THREADS), m.optBoolean(MirrorTests.THERMAL))
                ScreenMirror.start(context, connection, id, m.optInt("maxSize", 1280), m.optBoolean("rotate"), m.optInt("bitrate", 0), lowLatency, m.optInt("startBitrate", 0), tests)
            }
            ShareHold.REQUEST -> null.also { ScreenMirror.resume(context, connection, id, m) }
            "screen.set" -> ScreenMirror.set(connection, m)
            "screen.key" -> ok.also { ScreenMirror.keyFrame(connection) }
            "screen.audio.set" -> MirrorAudio.set(context, connection, m)
            in LinkControl.REQUESTS -> LinkControl.handle(context, connection, type, m)
            // Suspends while the person is asked on the phone (up to a minute), off the reader thread.
            in LinkAgent.REQUESTS -> LinkAgent.handle(context, connection, type, m)
            // Suspends up to AgentWait.MAX_MS while an agent waits for the person or the screen.
            AgentWait.REQUEST -> LinkAgent.guarded(connection, m.optString("agent")) {
                LinkAgent.calling(connection.fingerprint, m.optString("agent"), m) { AgentPointer.waiting { AgentWait.wait(context, connection, m) } }
            }
            // Inside the agent's call, so a step handed over in a background run is told apart ([DevDisplay.hiddenId]).
            AgentWait.HANDOFF -> LinkAgent.calling(connection.fingerprint, m.optString("agent"), m) { AgentWait.handOffFromAgent(context, connection, m) }
            in LinkLauncher.REQUESTS -> LinkLauncher.handle(context, type, m)
            // dev.result and dev.shell suspend (up to a minute), off the reader thread.
            in DevMode.REQUESTS -> DevMode.handle(context, connection, type, m)
            // Suspends while a fingerprint is asked for (up to 20 s), off the reader thread.
            in LinkUnlock.REQUESTS -> LinkUnlock.handle(context, connection, type, m)
            "camera.capture" -> null.also {
                requireCamera(context)
                LinkCamera.capture(context, connection, id, m.optString("mode", LinkCamera.PHOTO))
            }
            "camera.start" -> null.also {
                requireCamera(context)
                LinkCamera.start(context, connection, id, m.optString("facing"), m.optInt("maxSize", 1280))
            }
            "camera.set" -> null.also {
                requireCamera(context)
                LinkCamera.set(connection, m) { state, error ->
                    if (error != null) connection.replyError(id, error) else connection.reply(id, state ?: JSONObject())
                }
            }
            PhoneMic.ASK -> PhoneMic.ask(context, connection, m)
            "camera.key" -> ok.also { LinkCamera.live?.takeIf { it.connection === connection }?.wantKey() }
            else -> throw LinkError.unsupported()
        }
    }

    /** The strings of the list [key], or null when it isn't one. */
    private fun strings(m: JSONObject, key: String): List<String>? =
        m.optJSONArray(key)?.let { list -> (0 until list.length()).map { list.optString(it) } }

    private fun requireNotifications(context: Context) {
        if (!LinkFeatures.notifications(context)) throw LinkError.denied("Notifications are off in Settings > Computers")
    }

    private fun requireCamera(context: Context) {
        if (!Prefs(context).companionCamera) throw LinkError.denied(LinkCamera.OFF)
    }

    private val requests = LinkRichNotifications.REQUESTS + LinkControl.REQUESTS + LinkLauncher.REQUESTS + LinkSystem.REQUESTS + LinkAgent.REQUESTS + LinkUnlock.REQUESTS + PhoneMic.REQUESTS + DevMode.REQUESTS + setOf(
        AgentWait.REQUEST, AgentWait.HANDOFF, LinkNotifHistory.REQUEST,
        "notif.list", "notif.reply", "notif.action", "app.icon",
        "sms.threads", "sms.messages", "sms.send", "sms.read",
        "call.answer", "call.decline", "call.dial", "contacts.search", "contacts.list",
        "calllog.list", "sms.thumb", "sms.part", "mms.send",
        "photos.recent", "photos.thumb", "photos.get",
        "files.roots", "files.list", "files.stat", "files.search", "files.get", "files.mkdir", "files.rename", "files.delete",
        "files.move", "files.thumb", "files.recent", "files.usage", "files.trash", "files.replace", "files.trashed", "files.restore", "files.trashEmpty",
        "device.status", "device.glance", "device.volume", "ringer.set", "dnd.set", "find.ring", "media.control",
        "proximity.key",
        "apps.list", "app.open", "app.shortcuts",
        "deep.state", "deep.start", "deep.end", "profile.set",
        "sync.list", "sync.upsert", "sync.delete", "screentime.days",
        "assistant.ask", "chats.list", "chats.get", "chats.send", "chats.thumb", "chats.file",
        "screen.start", ShareHold.REQUEST, PhoneWake.REQUEST, "screen.set", "screen.key", "screen.audio.set",
        "camera.capture", "camera.start", "camera.set", "camera.key",
    )
}

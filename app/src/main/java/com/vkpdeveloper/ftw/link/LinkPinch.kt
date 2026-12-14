package com.vkpdeveloper.ftw.link

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/**
 * `control.pinch`: a pinch on the computer (a trackpad pinch, or Alt and
 * drag with a mouse) as two fingers on the phone, sent as it happens, like
 * `control.touch` for one finger. Only to a computer that controls the
 * phone now, gated exactly as [LinkControl] gates a touch; listed in
 * `hello.features` as [FEATURE] while control is on (Android 8+, which can
 * hold fingers down between parts).
 */
object LinkPinch {
    const val FEATURE = "pinch"

    /** A pinch held with no part for this long lifts: the computer went away mid-pinch. */
    private const val IDLE_MS = LinkControl.TOUCH_IDLE_MS
    /** A held pinch's times run this long. */
    private const val MAX_MS = 3_600_000L
    /** At most this many points a part: the computer sends no more. */
    private const val MAX_POINTS = 400

    /** Control is on, and Android can hold two fingers down between the parts of a pinch. */
    fun available(context: Context): Boolean = canPinch() && LinkControl.available(context)

    fun canPinch(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    private class Held(
        val connection: LinkConnection,
        val session: ScreenMirror.Session,
        val pinch: LivePinch,
        val screenW: Int,
        val screenH: Int,
        @Volatile var heard: Long,
    )

    private val lock = Any()
    private var held: Held? = null
    private val main = Handler(Looper.getMainLooper())
    private val idleCheck = object : Runnable {
        override fun run() {
            synchronized(lock) {
                val fingers = held ?: return
                if (SystemClock.uptimeMillis() - fingers.heard < IDLE_MS) {
                    main.postDelayed(this, IDLE_MS / 3)
                    return
                }
                runCatching { fingers.pinch.move(emptyList(), lift = true) }
                held = null
            }
        }
    }

    /**
     * One part of a pinch, on the connection's reader thread so the parts play
     * in the order they came. The press ([LinkControl.DOWN]) carries an [id]
     * and is answered, refused as control.touch would be; the moves and the
     * release are events, and one that no pinch is down for is dropped.
     */
    fun pinch(context: Context, connection: LinkConnection, m: JSONObject, id: Int?) {
        LinkControl.heard(connection)
        try {
            part(context, connection, m)
            if (id != null) connection.reply(id)
        } catch (e: LinkError) {
            if (id != null) connection.replyError(id, e)
        } catch (e: Exception) {
            Log.w("LinkPinch", "control.pinch failed", e)
            if (id != null) connection.replyError(id, LinkError.failed("The phone did not take the pinch"))
        }
    }

    private fun part(context: Context, connection: LinkConnection, m: JSONObject) {
        val phase = m.optString("phase")
        if (phase == LinkControl.DOWN) {
            val points = parsePairs(m.optJSONArray("path")).ifEmpty { throw LinkError.failed("No pinch") }
            return down(context, connection, points.first())
        }
        if (phase != LinkControl.MOVE && phase != LinkControl.UP && phase != LinkControl.CANCEL) {
            throw LinkError.unsupported("This phone does not know $phase")
        }
        val points = parsePairs(m.optJSONArray("path"))
        synchronized(lock) {
            val fingers = held?.takeIf { it.connection === connection } ?: return
            val lift = phase != LinkControl.MOVE
            if (!LinkControl.controlling(fingers.session)) {
                // Control ended mid-pinch; lift already let go.
                held = null
                return
            }
            fingers.heard = SystemClock.uptimeMillis()
            val session = fingers.session
            val path = points.map { toScreen(it, session.width, session.height, fingers.screenW, fingers.screenH) }
            val ok = fingers.pinch.move(if (phase == LinkControl.CANCEL) emptyList() else path, lift)
            if (lift || !ok || !fingers.pinch.isDown) held = null
        }
    }

    private fun down(context: Context, connection: LinkConnection, start: Spread) {
        val (session, service) = LinkControl.controlled(context, connection)
        val hands = service.twoFingers() ?: throw LinkError.unsupported("Pinching needs Android 8 or newer")
        val (screenW, screenH) = service.screenSize()
        val a = LinkControl.toScreen(start.ax, start.ay, session.width, session.height, screenW, screenH, clamp = false)
        val b = LinkControl.toScreen(start.bx, start.by, session.width, session.height, screenW, screenH, clamp = true)
        if (a == null) throw LinkError.failed("That was outside the phone's screen")
        // The pinch takes the place of a finger still held from control.touch.
        LinkControl.dropTouch()
        synchronized(lock) {
            held = null
            val pinch = LivePinch(hands) { SystemClock.uptimeMillis() }
            if (!pinch.down(a, b!!)) throw LinkError.failed("The phone did not take the pinch")
            held = Held(connection, session, pinch, screenW, screenH, SystemClock.uptimeMillis())
            main.removeCallbacks(idleCheck)
            main.postDelayed(idleCheck, IDLE_MS / 3)
        }
    }

    /** Lets go of a pinch still held: control or the share ended under it. */
    internal fun lift() {
        synchronized(lock) {
            val fingers = held ?: return
            held = null
            runCatching { fingers.pinch.move(emptyList(), lift = true) }
        }
    }

    /** Forgets a pinch still held: another gesture took its place on the phone, which cuts it off by itself. */
    internal fun drop() {
        synchronized(lock) { held = null }
    }

    /** Both fingers at one moment: 0..1 of the mirrored frame each, and ms since the press. */
    data class Spread(val ax: Float, val ay: Float, val bx: Float, val by: Float, val t: Long)

    /** `path` is a flat array: ax, ay, bx, by, t, ax, ay… No points is no points: a part that only says the fingers are still down. */
    fun parsePairs(array: JSONArray?): List<Spread> {
        if (array == null) return emptyList()
        val count = min(array.length() / 5, MAX_POINTS)
        return List(count) { i ->
            val v = FloatArray(4) { k -> array.optDouble(i * 5 + k).toFloat() }
            if (v.any { !it.isFinite() }) throw LinkError.failed("No pinch")
            Spread(v[0], v[1], v[2], v[3], array.optLong(i * 5 + 4).coerceIn(0, MAX_MS))
        }
    }

    private fun toScreen(p: Spread, frameW: Int, frameH: Int, screenW: Int, screenH: Int): LivePinch.Two = LivePinch.Two(
        LinkControl.toScreen(p.ax, p.ay, frameW, frameH, screenW, screenH, clamp = true)!!,
        LinkControl.toScreen(p.bx, p.by, frameW, frameH, screenW, screenH, clamp = true)!!,
        p.t,
    )
}

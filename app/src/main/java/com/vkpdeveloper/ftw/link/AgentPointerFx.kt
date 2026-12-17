package com.vkpdeveloper.ftw.link

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Show pointer's smaller effects, drawn around the pointer by
 * [AgentPointerView]: the reticle that closes on a target before a tap, a
 * long press's filling ring, a swipe's fading trail, the arrow at the edge a
 * scroll goes toward, the caret while typing, the scan line while the agent
 * reads, the check that pops when a result is confirmed, copied text riding
 * the pointer, the breathing halo while the agent waits, and other agents'
 * dimmed pointers where they last acted.
 *
 * Each keeps its own clock and says whether it still moves ([busy]) or when
 * it next changes ([nextWake]), so the view asks for frames only while
 * something moves and wakes only for a blink or a slow breath. In [calm]
 * (Remove animations is on) nothing moves on its own: the reticle, ring,
 * caret and halo show still, and the scan line, edge arrow and trail don't
 * show. Everything is in screen pixels. Main thread only.
 */
internal class AgentPointerFx(private val dp: Float, private val arrow: Path) {
    /** The person turned animations off: still shapes, nothing moving on its own. */
    var calm = false

    // ---- the reticle ----

    private val aimBox = RectF()
    /** When the reticle starts closing in; [NEVER] with none. */
    private var aimFrom = NEVER
    /** When the tap it aimed for landed; [NEVER] until then. */
    private var aimTouch = NEVER

    /** Aims at the target (l, t, r, b): the reticle starts closing in at [closeAt], to sit on it as the tap lands. */
    fun aim(l: Float, t: Float, r: Float, b: Float, closeAt: Long) {
        aimBox.set(l, t, r, b)
        aimFrom = closeAt
        aimTouch = NEVER
    }

    /** The tap landed: the reticle stays a moment and fades. */
    fun touched(now: Long) {
        if (aimFrom != NEVER && aimTouch == NEVER) aimTouch = now
    }

    private fun aimAlpha(now: Long): Float {
        if (aimFrom == NEVER || now < aimFrom) return 0f
        if (aimTouch == NEVER) {
            // A tap that never came (dropped, or the agent ran ahead): it goes.
            if (now - aimFrom > AgentPointerRules.RETICLE_MS + AIM_LOST_MS) {
                aimFrom = NEVER
                return 0f
            }
            return if (calm) 1f else min(1f, (now - aimFrom).toFloat() / (AgentPointerRules.RETICLE_MS * 0.6f))
        }
        val after = now - aimTouch - AgentPointerRules.RETICLE_STAY_MS
        if (after <= 0L) return 1f
        if (after >= OUT_MS) {
            aimFrom = NEVER
            return 0f
        }
        return 1f - after.toFloat() / OUT_MS
    }

    // ---- a long press's ring ----

    private var holdX = 0f
    private var holdY = 0f
    private var holdAt = NEVER
    private var holdMs = 0L
    private var holdEnd = NEVER

    /** A press held at (x, y) for [ms]: a ring fills around it over that time. */
    fun hold(x: Float, y: Float, now: Long, ms: Long) {
        holdX = x
        holdY = y
        holdAt = now
        holdMs = ms.coerceAtLeast(1L)
        holdEnd = NEVER
    }

    /** The press let go: the ring fades. */
    fun release(now: Long) {
        if (holdAt != NEVER && holdEnd == NEVER) holdEnd = now
    }

    // ---- a swipe's trail ----

    private val trail = FloatArray(TRAIL_POINTS * 2)
    private var trailCount = 0
    private var trailEnd = NEVER
    private val trailPath = Path()

    /** A finger goes down at (x, y) for a swipe or scroll: its trail starts. */
    fun trailStart(x: Float, y: Float) {
        trailCount = 0
        trailEnd = NEVER
        trailAdd(x, y)
    }

    /** The finger is at (x, y) now. */
    fun trailAdd(x: Float, y: Float) {
        if (trailEnd != NEVER) return
        val n = trailCount
        if (n > 0 && hypot(x - trail[2 * n - 2], y - trail[2 * n - 1]) < TRAIL_STEP_DP * dp) return
        if (n == TRAIL_POINTS) {
            // A long drag: every other point goes, so the whole path still fits.
            var k = 0
            for (i in 0 until n step 2) {
                trail[2 * k] = trail[2 * i]
                trail[2 * k + 1] = trail[2 * i + 1]
                k++
            }
            trailCount = k
        }
        trail[2 * trailCount] = x
        trail[2 * trailCount + 1] = y
        trailCount++
    }

    /** The finger lifted: the trail fades over [AgentPointerRules.TRAIL_FADE_MS]. */
    fun trailEnd(now: Long) {
        if (trailCount > 0 && trailEnd == NEVER) trailEnd = now
        if (calm) trailCount = 0
    }

    // ---- the edge arrow ----

    private var edgeWay = ""
    private var edgeAt = NEVER

    /** A scroll toward [direction] (down shows what's further down): an arrow at that edge, as content comes in from there. */
    fun edge(direction: String, now: Long) {
        if (calm) return
        edgeWay = direction
        edgeAt = now
    }

    // ---- the caret ----

    private var caretX = 0f
    private var caretY = 0f
    private var caretH = 0f
    private var caretAt = NEVER
    private var caretUntil = NEVER

    /** Typing at (x, y) in a field whose text is [height] tall: a caret blinks there. */
    fun caret(x: Float, y: Float, height: Float, now: Long) {
        caretX = x
        caretY = y
        caretH = height
        caretAt = now
        caretUntil = NEVER
    }

    /** Typing is done: the caret stays a moment, unless the agent moves on first ([caretOff]). */
    fun caretDone(now: Long) {
        if (caretAt != NEVER && caretUntil == NEVER) caretUntil = now + AgentPointerRules.CARET_STAY_MS
    }

    fun caretOff() {
        caretAt = NEVER
    }

    // ---- the scan line ----

    private var scanAt = NEVER

    /** The agent reads the screen: a line sweeps down it once. */
    fun scan(now: Long) {
        if (calm) return
        scanAt = now
    }

    // ---- the check ----

    private var popAt = NEVER

    /** A result was checked and holds: a small check pops beside the pointer. */
    fun pop(now: Long) {
        popAt = now
    }

    // ---- carried text ----

    private var chip: String? = null
    private var chipAt = NEVER
    private var chipWords = ""
    private var dropAt = NEVER
    private var dropX = 0f
    private var dropY = 0f
    private var dropFromX = 0f
    private var dropFromY = 0f

    /** Copied text rides the pointer as a small chip, until it is put somewhere or [AgentPointerRules.CARRY_MS] pass. */
    fun carry(text: String, now: Long) {
        val shown = AgentPointerRules.chipText(text)
        if (shown.isEmpty()) return
        chip = shown
        chipWords = text.trim()
        chipAt = now
        dropAt = NEVER
    }

    /** Text is carried, not yet put anywhere or timed out. */
    fun carrying(now: Long): Boolean = chip != null && dropAt == NEVER && now - chipAt < AgentPointerRules.CARRY_MS

    /** Whether typing [typed] puts the carried text in. */
    fun carries(typed: String?): Boolean {
        val carried = chipWords
        val put = typed?.trim().orEmpty()
        if (put.length < MIN_PASTE || carried.isEmpty() || chip == null || dropAt != NEVER) return false
        return put.contains(carried) || carried.contains(put)
    }

    /** The chip drops from where it rides beside the pointer at (px, py) into the place at (x, y), as text pasted. */
    fun drop(px: Float, py: Float, x: Float, y: Float, now: Long) {
        if (chip == null || dropAt != NEVER) return
        if (calm) {
            // With animations off the chip is simply gone once pasted.
            chip = null
            return
        }
        dropFromX = px + CHIP_DX * dp
        dropFromY = py + CHIP_DY * dp
        dropX = x
        dropY = y
        dropAt = now
    }

    // ---- other agents ----

    private class Ghost(val color: Int, val x: Float, val y: Float, val at: Long)
    private val ghosts = ArrayList<Ghost>()

    /** Another agent stopped acting at (x, y): its pointer stays there, dimmed, a while. */
    fun ghost(color: Int, x: Float, y: Float, now: Long) {
        ghosts.removeAll { it.color == color }
        ghosts += Ghost(color, x, y, now)
        while (ghosts.size > MAX_GHOSTS) ghosts.removeAt(0)
    }

    /** The agent in [color] acts again: its pointer is the live one, not a ghost. */
    fun unghost(color: Int) {
        ghosts.removeAll { it.color == color }
    }

    // ---- waiting ----

    private var waitOn = false
    private var waitAt = NEVER
    private var waitOff = NEVER

    /** The agent waits ([on]) on the phone or a screen loading; the halo shows once it has lasted [AgentPointerRules.LOAD_GRACE_MS]. */
    fun waiting(on: Boolean, now: Long) {
        if (on == waitOn) return
        waitOn = on
        if (on) {
            waitAt = now
            waitOff = NEVER
        } else {
            // A wait too short to have shown leaves nothing to fade.
            waitOff = if (waitAt != NEVER && now - waitAt >= AgentPointerRules.LOAD_GRACE_MS) now else NEVER
            waitAt = NEVER
        }
    }

    // ---- frames ----

    /** Something moves this frame: frames are wanted at the screen's rate. */
    fun busy(now: Long): Boolean {
        if (calm) return dropAt != NEVER && now - dropAt < AgentPointerRules.DROP_MS
        val aiming = aimFrom != NEVER && now >= aimFrom &&
            (aimTouch == NEVER || now - aimTouch < AgentPointerRules.RETICLE_STAY_MS + OUT_MS)
        val holding = holdAt != NEVER && (holdEnd == NEVER || now - holdEnd < OUT_MS)
        val trailing = trailCount > 0 && (trailEnd == NEVER || now - trailEnd < AgentPointerRules.TRAIL_FADE_MS)
        val chipMoving = chip != null && (
            dropAt != NEVER ||
                now - chipAt < CHIP_IN_MS ||
                now - chipAt in AgentPointerRules.CARRY_MS..(AgentPointerRules.CARRY_MS + OUT_MS)
            )
        return aiming || holding || trailing || chipMoving ||
            (edgeAt != NEVER && now - edgeAt < AgentPointerRules.EDGE_ARROW_MS) ||
            (scanAt != NEVER && now - scanAt < AgentPointerRules.SCAN_MS) ||
            (popAt != NEVER && now - popAt < AgentPointerRules.POP_MS) ||
            (waitOff != NEVER && now - waitOff < OUT_MS) ||
            ghosts.any { now - it.at >= AgentPointerRules.GHOST_MS - GHOST_FADE_MS }
    }

    /**
     * With nothing moving: how long until the next slow change (the caret's
     * blink, a breath of the halo, a ghost starting to fade, the chip
     * timing out), or 0 for none.
     */
    fun nextWake(now: Long): Long {
        var wake = Long.MAX_VALUE
        fun at(ms: Long) {
            if (ms in 1 until wake) wake = ms
        }
        if (caretAt != NEVER) {
            if (caretUntil != NEVER) at(caretUntil - now)
            if (!calm) at(AgentPointerRules.CARET_BLINK_MS - (now - caretAt) % AgentPointerRules.CARET_BLINK_MS)
        }
        if (waitOn && waitAt != NEVER) {
            val e = now - waitAt
            if (e < AgentPointerRules.LOAD_GRACE_MS) at(AgentPointerRules.LOAD_GRACE_MS - e) else if (!calm) at(AgentPointerRules.WAIT_FRAME_MS)
        }
        if (chip != null && dropAt == NEVER) at(chipAt + AgentPointerRules.CARRY_MS - now)
        for (g in ghosts) at(g.at + AgentPointerRules.GHOST_MS - GHOST_FADE_MS - now)
        if (calm) {
            if (aimTouch != NEVER) at(aimTouch + AgentPointerRules.RETICLE_STAY_MS + OUT_MS - now)
            if (holdEnd != NEVER) at(holdEnd + OUT_MS - now)
            if (popAt != NEVER) at(popAt + AgentPointerRules.POP_MS - now)
        }
        return if (wake == Long.MAX_VALUE) 0L else wake
    }

    /** Forgets everything, as when the pointer steps aside. */
    fun clear() {
        aimFrom = NEVER
        holdAt = NEVER
        trailCount = 0
        edgeAt = NEVER
        caretAt = NEVER
        scanAt = NEVER
        popAt = NEVER
        chip = null
        dropAt = NEVER
        ghosts.clear()
        waitOn = false
        waitAt = NEVER
        waitOff = NEVER
    }

    // ---- drawing ----

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val band = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val rect = RectF()

    /** The scan line, across the screen (l, t, r, b), under everything else. */
    fun drawScan(canvas: Canvas, now: Long, l: Float, t: Float, r: Float, b: Float, accent: Int) {
        if (scanAt == NEVER) return
        val e = now - scanAt
        if (e >= AgentPointerRules.SCAN_MS) {
            scanAt = NEVER
            return
        }
        val a = AgentPointerRules.scanAlpha(e)
        if (a <= 0f) return
        val y = t + (b - t) * AgentPointerRules.scanAt(e)
        val glow = 56f * dp
        band.shader = LinearGradient(0f, y - glow, 0f, y, Color.TRANSPARENT, faded(accent, 0.13f * a), Shader.TileMode.CLAMP)
        canvas.drawRect(l, y - glow, r, y, band)
        band.shader = LinearGradient(l, 0f, r, 0f, intArrayOf(Color.TRANSPARENT, faded(accent, 0.75f * a), faded(accent, 0.75f * a), Color.TRANSPARENT), floatArrayOf(0f, 0.15f, 0.85f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(l, y - 1f * dp, r, y + 1f * dp, band)
        band.shader = null
    }

    /** Other agents' pointers, dimmed where they last acted. */
    fun drawGhosts(canvas: Canvas, now: Long) {
        if (ghosts.isEmpty()) return
        ghosts.removeAll { now - it.at >= AgentPointerRules.GHOST_MS }
        for (g in ghosts) {
            val left = AgentPointerRules.GHOST_MS - (now - g.at)
            val a = GHOST_ALPHA * min(1f, left.toFloat() / GHOST_FADE_MS)
            canvas.save()
            canvas.translate(g.x, g.y)
            canvas.scale(GHOST_SCALE, GHOST_SCALE)
            line.strokeWidth = 2.6f * dp
            line.color = faded(if (AgentPointerRules.isLight(g.color)) EDGE_ON_LIGHT else Color.WHITE, a)
            canvas.drawPath(arrow, line)
            solid.color = faded(g.color, a)
            canvas.drawPath(arrow, solid)
            canvas.restore()
        }
    }

    /** A swipe's path, fading once the finger lifts. */
    fun drawTrail(canvas: Canvas, now: Long, accent: Int) {
        val n = trailCount
        if (n < 2) return
        val fade = if (trailEnd == NEVER) 1f else 1f - (now - trailEnd).toFloat() / AgentPointerRules.TRAIL_FADE_MS
        if (fade <= 0f) {
            trailCount = 0
            return
        }
        path.rewind()
        path.moveTo(trail[0], trail[1])
        for (i in 1 until n) path.lineTo(trail[2 * i], trail[2 * i + 1])
        line.shader = LinearGradient(trail[0], trail[1], trail[2 * n - 2], trail[2 * n - 1], faded(accent, 0.05f * fade), faded(accent, 0.42f * fade), Shader.TileMode.CLAMP)
        line.strokeWidth = 5f * dp
        canvas.drawPath(path, line)
        line.shader = null
    }

    /** The arrow at the edge a scroll goes toward, nudging that way. */
    fun drawEdge(canvas: Canvas, now: Long, l: Float, t: Float, r: Float, b: Float, accent: Int) {
        if (edgeAt == NEVER) return
        val e = now - edgeAt
        if (e >= AgentPointerRules.EDGE_ARROW_MS) {
            edgeAt = NEVER
            return
        }
        val q = e.toFloat() / AgentPointerRules.EDGE_ARROW_MS
        val a = min(1f, q * 6f) * min(1f, (1f - q) * 4f)
        val (x, y, deg) = AgentPointerRules.edgeArrow(edgeWay, l, t, r, b, dp).let { Triple(it[0], it[1], it[2]) }
        val nudge = 4f * dp * sin(q * 2f * PI.toFloat() * 2f)
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(deg)
        canvas.translate(nudge, 0f)
        solid.color = faded(accent, 0.88f * a)
        canvas.drawCircle(0f, 0f, 15f * dp, solid)
        val s = 5f * dp
        path.rewind()
        path.moveTo(-s * 0.6f, -s)
        path.lineTo(s * 0.6f, 0f)
        path.lineTo(-s * 0.6f, s)
        line.color = faded(Color.WHITE, a)
        line.strokeWidth = 2.4f * dp
        canvas.drawPath(path, line)
        canvas.restore()
    }

    /** The reticle's four corners closing on the target. */
    fun drawReticle(canvas: Canvas, now: Long, accent: Int) {
        val a = aimAlpha(now)
        if (a <= 0f) return
        val gap = if (calm || aimTouch != NEVER) 0f else AgentPointerRules.reticleGap(now - aimFrom) * dp
        val pad = 3f * dp + gap
        val l = aimBox.left - pad
        val t = aimBox.top - pad
        val r = aimBox.right + pad
        val b = aimBox.bottom + pad
        val arm = min(10f * dp, min(r - l, b - t) / 3f)
        path.rewind()
        path.moveTo(l, t + arm)
        path.lineTo(l, t)
        path.lineTo(l + arm, t)
        path.moveTo(r - arm, t)
        path.lineTo(r, t)
        path.lineTo(r, t + arm)
        path.moveTo(r, b - arm)
        path.lineTo(r, b)
        path.lineTo(r - arm, b)
        path.moveTo(l + arm, b)
        path.lineTo(l, b)
        path.lineTo(l, b - arm)
        shade.color = Color.argb((60 * a).toInt(), 0, 0, 0)
        shade.strokeWidth = 4f * dp
        canvas.drawPath(path, shade)
        line.color = faded(accent, a)
        line.strokeWidth = 2.2f * dp
        canvas.drawPath(path, line)
    }

    /** A long press's ring, filling around the press as it holds. */
    fun drawHold(canvas: Canvas, now: Long, accent: Int) {
        if (holdAt == NEVER) return
        val out = if (holdEnd == NEVER) 1f else 1f - (now - holdEnd).toFloat() / OUT_MS
        if (out <= 0f) {
            holdAt = NEVER
            return
        }
        val p = if (calm) 1f else ((now - holdAt).toFloat() / holdMs).coerceIn(0f, 1f)
        val radius = 21f * dp
        rect.set(holdX - radius, holdY - radius, holdX + radius, holdY + radius)
        line.strokeWidth = 3f * dp
        line.color = faded(accent, 0.22f * out)
        canvas.drawCircle(holdX, holdY, radius, line)
        line.color = faded(accent, out)
        canvas.drawArc(rect, -90f, 360f * p, false, line)
    }

    /** The caret, blinking where text goes in. */
    fun drawCaret(canvas: Canvas, now: Long, accent: Int) {
        if (caretAt == NEVER) return
        if (caretUntil != NEVER && now >= caretUntil) {
            caretAt = NEVER
            return
        }
        if (!calm && !AgentPointerRules.caretOn(now - caretAt)) return
        val w = 2f * dp
        rect.set(caretX - w / 2f, caretY - caretH / 2f, caretX + w / 2f, caretY + caretH / 2f)
        solid.color = Color.argb(70, 0, 0, 0)
        canvas.drawRoundRect(rect.left - 1f * dp, rect.top - 1f * dp, rect.right + 1f * dp, rect.bottom + 1f * dp, w, w, solid)
        solid.color = accent
        canvas.drawRoundRect(rect, w / 2f, w / 2f, solid)
    }

    /** The waiting halo around the pointer's body at (x, y): a slow breath, with a short arc going round. */
    fun drawWaiting(canvas: Canvas, now: Long, x: Float, y: Float, c: Int, shown: Float) {
        val a = waitShown(now) * shown
        if (a <= 0f) return
        if (calm) {
            line.strokeWidth = 2f * dp
            line.color = faded(c, 0.5f * a)
            canvas.drawCircle(x, y, 17f * dp, line)
            return
        }
        val since = if (waitAt != NEVER) now - waitAt else 0L
        val b = AgentPointerRules.breath(since)
        val radius = (15f + 3.5f * b) * dp
        line.strokeWidth = 2f * dp
        line.color = faded(c, (0.18f + 0.3f * b) * a)
        canvas.drawCircle(x, y, radius, line)
        rect.set(x - radius, y - radius, x + radius, y + radius)
        line.strokeWidth = 2.6f * dp
        line.color = faded(c, 0.85f * a)
        canvas.drawArc(rect, 360f * (since % SPIN_MS) / SPIN_MS - 90f, 64f, false, line)
    }

    private fun waitShown(now: Long): Float {
        if (waitOn && waitAt != NEVER) {
            val e = now - waitAt - AgentPointerRules.LOAD_GRACE_MS
            if (e < 0L) return 0f
            return if (calm) 1f else min(1f, e.toFloat() / IN_MS)
        }
        if (waitOff == NEVER) return 0f
        val e = now - waitOff
        if (e >= OUT_MS) {
            waitOff = NEVER
            return 0f
        }
        return 1f - e.toFloat() / OUT_MS
    }

    /** The check beside the pointer at (x, y), popping in and fading. */
    fun drawPop(canvas: Canvas, now: Long, x: Float, y: Float) {
        if (popAt == NEVER) return
        val e = now - popAt
        if (e >= AgentPointerRules.POP_MS) {
            popAt = NEVER
            return
        }
        val a = AgentPointerRules.popAlpha(e)
        val s = if (calm) 1f else AgentPointerRules.popScale(e)
        if (a <= 0f || s <= 0f) return
        val cx = x + 21f * dp
        val cy = y - 5f * dp
        canvas.save()
        canvas.scale(s, s, cx, cy)
        solid.color = Color.argb((60 * a).toInt(), 0, 0, 0)
        canvas.drawCircle(cx + 0.6f * dp, cy + 1f * dp, 10.5f * dp, solid)
        solid.color = faded(Color.WHITE, a)
        canvas.drawCircle(cx, cy, 10.5f * dp, solid)
        solid.color = faded(CHECK_GREEN, a)
        canvas.drawCircle(cx, cy, 9f * dp, solid)
        path.rewind()
        path.moveTo(cx - 4f * dp, cy + 0.2f * dp)
        path.lineTo(cx - 1.2f * dp, cy + 3f * dp)
        path.lineTo(cx + 4.4f * dp, cy - 3f * dp)
        line.color = faded(Color.WHITE, a)
        line.strokeWidth = 2.2f * dp
        canvas.drawPath(path, line)
        canvas.restore()
    }

    /** The carried text's chip, riding below the pointer at (x, y), or dropping into where it was put. */
    fun drawChip(canvas: Canvas, now: Long, x: Float, y: Float, c: Int, shown: Float) {
        if (chip == null) return
        var cx = x + CHIP_DX * dp
        var cy = y + CHIP_DY * dp
        var scale = 1f
        var a: Float
        if (dropAt != NEVER) {
            val e = now - dropAt
            if (e >= AgentPointerRules.DROP_MS) {
                chip = null
                dropAt = NEVER
                return
            }
            val q = AgentPointerRules.cubicBezier(0.4f, 0f, 0.2f, 1f, e.toFloat() / AgentPointerRules.DROP_MS)
            cx = dropFromX + (dropX - dropFromX) * q
            cy = dropFromY + (dropY - dropFromY) * q
            scale = 1f - 0.6f * q
            a = 1f - q * q
        } else {
            val e = now - chipAt
            if (e >= AgentPointerRules.CARRY_MS + OUT_MS) {
                chip = null
                return
            }
            a = if (e > AgentPointerRules.CARRY_MS) 1f - (e - AgentPointerRules.CARRY_MS).toFloat() / OUT_MS else 1f
            if (!calm && e < CHIP_IN_MS) scale = 0.6f + 0.4f * AgentPointerRules.ease(e.toFloat() / CHIP_IN_MS)
            a *= shown
        }
        if (a <= 0f) return
        // A chip of text lines, never the words: what is copied may be a code, and the computer's text stays off the screen.
        val light = AgentPointerRules.isLight(c)
        val w = CHIP_LINE_DP * dp
        val padX = 7f * dp
        val h = 20f * dp
        canvas.save()
        canvas.scale(scale, scale, cx, cy)
        rect.set(cx, cy - h / 2f, cx + w + padX * 2f, cy + h / 2f)
        solid.color = Color.argb((55 * a).toInt(), 0, 0, 0)
        canvas.drawRoundRect(rect.left + 0.6f * dp, rect.top + 1f * dp, rect.right + 0.6f * dp, rect.bottom + 1f * dp, h / 2f, h / 2f, solid)
        solid.color = faded(c, a)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, solid)
        line.color = faded(if (light) EDGE_ON_LIGHT else Color.WHITE, 0.9f * a)
        line.strokeWidth = 1.4f * dp
        canvas.drawRoundRect(rect, h / 2f, h / 2f, line)
        line.color = faded(if (light) EDGE_ON_LIGHT else Color.WHITE, 0.85f * a)
        line.strokeWidth = 2f * dp
        canvas.drawLine(cx + padX, cy - 3f * dp, cx + padX + w, cy - 3f * dp, line)
        canvas.drawLine(cx + padX, cy + 3f * dp, cx + padX + w * 0.6f, cy + 3f * dp, line)
        canvas.restore()
    }

    companion object {
        /** The carried chip's text lines are this long (dp). */
        private const val CHIP_LINE_DP = 22f
        /** Typed text this short is no paste of what is carried. */
        private const val MIN_PASTE = 3
        const val NEVER = Long.MAX_VALUE
        const val TRAIL_POINTS = 64
        const val TRAIL_STEP_DP = 3f
        const val MAX_GHOSTS = 3
        const val GHOST_ALPHA = 0.38f
        const val GHOST_SCALE = 0.85f
        const val GHOST_FADE_MS = 600L
        const val AIM_LOST_MS = 900L
        const val IN_MS = 200L
        const val OUT_MS = 180L
        const val CHIP_IN_MS = 180L
        const val SPIN_MS = 1_800L
        /** Where the chip rides, from the pointer's tip, in dp. */
        const val CHIP_DX = 14f
        const val CHIP_DY = 27f
        val CHECK_GREEN = Color.rgb(34, 197, 94)
        val EDGE_ON_LIGHT = Color.rgb(24, 24, 27)

        /** [color] at [alpha] (0 to 1). */
        fun faded(color: Int, alpha: Float): Int = (color and 0xFFFFFF) or ((255f * alpha.coerceIn(0f, 1f)).toInt() shl 24)
    }
}

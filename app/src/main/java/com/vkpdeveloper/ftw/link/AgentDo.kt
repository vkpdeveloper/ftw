package com.vkpdeveloper.ftw.link

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Browser
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.link.LinkControl.Plan
import com.vkpdeveloper.ftw.link.LinkControl.Px
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * The direct ways an agent gets something done on the phone (full build, the
 * `agentDo` feature): `intent` starts a timer, an alarm, a link, a share, a
 * search or a Settings page in one go ([AgentIntentSpec]); `set` puts a
 * slider, picker or number wheel at a value in one request, stepping it on
 * the phone ([AgentPick]). Payment and banking apps and apps behind App lock
 * stay out of reach.
 */
internal object AgentDo {
    const val FEATURE = "agentDo"

    private const val NO_HANDLER = "No app on the phone handles that"
    /** Android's own chooser, when more than one app could open it. */
    private val RESOLVERS = setOf("android", "com.android.intentresolver")

    /**
     * How often a step's result is looked for, and for how long after a
     * scroll action or a drag. Most wheels show the new value well within
     * the first; it only runs out when the step didn't move the wheel.
     */
    private const val POLL_MS = 25L
    private const val STEP_WAIT_MS = 350L
    /** How long a burst of steps ([AgentPick.Walk.burstRows]) is waited on at most, and how long the wheel holds still before it counts as stopped. */
    private const val BURST_WAIT_MS = 1_500L
    private const val STILL_MS = 350L
    private const val DRAG_WAIT_MS = 400L
    private const val DRAG_MS = 250L
    /** A wheel at the value is looked at again this long after, in case it was still turning. */
    private const val SNAP_MS = 120L
    private const val PROGRESS_WAIT_MS = 300L
    /** Rows a wheel shows when its rows can't be counted. */
    private const val ROWS = 3
    private const val MAX_LOOK = 80

    // ---- intent ------------------------------------------------------------------

    /** Where an intent went: the app ([pkg], [app]), and whether Android asked which app ([chooser]). */
    class Started(val pkg: String, val app: String, val chooser: Boolean)

    /**
     * Starts [spec] once its app is known and allowed; [live] runs just before
     * the start, to refuse it when the agent's session ended meanwhile.
     */
    fun intent(context: Context, spec: AgentIntentSpec, live: () -> Unit): Started {
        val (intent, started) = resolved(context, spec)
        live()
        LinkApps.start(context, intent)
        return started
    }

    /** [spec] as an intent, with the app it goes to once that is known and allowed, not yet started. */
    fun resolved(context: Context, spec: AgentIntentSpec): Pair<Intent, Started> {
        spec.pkg?.let { allowed(context, it) }
        val intent = build(context, spec)
        val pm = context.packageManager
        var info = resolve(pm, intent, PackageManager.MATCH_DEFAULT_ONLY)
        if (info == null && intent.`package` != null) {
            // An app's own search screen often isn't a default handler: start it by name.
            info = resolve(pm, intent, 0)?.takeIf { found -> found.activityInfo?.packageName.let { it != null && it !in RESOLVERS } }
            info?.activityInfo?.let { intent.setClassName(it.packageName, it.name) }
        }
        val pkg = info?.activityInfo?.packageName ?: throw LinkError.failed(NO_HANDLER)
        val chooser = pkg in RESOLVERS
        if (!chooser) allowed(context, pkg)
        return intent to Started(pkg, AgentScreen.appLabel(context, pkg), chooser)
    }

    private fun allowed(context: Context, pkg: String) {
        AgentScreen.ensureAllowedApp(context, pkg)
        if (DeepModeManager.isActive(context) && DeepModeManager.isBlockedApp(pkg)) throw LinkError.denied("Deep mode is on")
    }

    @Suppress("DEPRECATION")
    private fun resolve(pm: PackageManager, intent: Intent, flags: Int): ResolveInfo? =
        runCatching { pm.resolveActivity(intent, flags) }.getOrNull()

    private fun build(context: Context, spec: AgentIntentSpec): Intent = when (spec) {
        is AgentIntentSpec.Timer -> Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, spec.seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, !spec.show)
            .apply { spec.message?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) } }
        is AgentIntentSpec.Alarm -> Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, spec.hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, spec.minutes)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, !spec.show)
            .apply { spec.message?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) } }
        is AgentIntentSpec.View -> Intent(Intent.ACTION_VIEW, Uri.parse(spec.url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .apply {
                spec.pkg?.let { setPackage(it) }
                if (spec.newTab) {
                    // A new id each time, so the browser opens a new tab rather than reusing the last one it opened for this app.
                    putExtra(Browser.EXTRA_CREATE_NEW_TAB, true)
                    putExtra(Browser.EXTRA_APPLICATION_ID, "${context.packageName}.agent.${SystemClock.elapsedRealtimeNanos()}")
                }
            }
        is AgentIntentSpec.Share -> Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, spec.text)
            .setPackage(spec.pkg)
            .apply { spec.subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) } }
        is AgentIntentSpec.Search -> {
            val pkg = spec.pkg
            if (pkg != null) {
                Intent(Intent.ACTION_SEARCH).setPackage(pkg).putExtra(SearchManager.QUERY, spec.query)
            } else {
                Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, spec.query)
            }
        }
        is AgentIntentSpec.Page -> Intent(settingsAction(spec.page))
    }

    private fun settingsAction(page: String): String = when (page) {
        "about" -> Settings.ACTION_DEVICE_INFO_SETTINGS
        "wifi" -> Settings.ACTION_WIFI_SETTINGS
        "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
        "display" -> Settings.ACTION_DISPLAY_SETTINGS
        "sound" -> Settings.ACTION_SOUND_SETTINGS
        "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
        "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
        "date" -> Settings.ACTION_DATE_SETTINGS
        "language" -> Settings.ACTION_LOCALE_SETTINGS
        "apps" -> Settings.ACTION_APPLICATION_SETTINGS
        else -> Settings.ACTION_SETTINGS
    }

    // ---- set ---------------------------------------------------------------------

    /**
     * A slider or other view with a range, set with Android's set-progress
     * action. Null when [node] doesn't offer it or didn't take it; fails when
     * it took it but stayed where it was; the value it shows after, else.
     */
    suspend fun setProgress(node: AccessibilityNodeInfo, want: Double): String? {
        runCatching { node.refresh() }
        val range = node.rangeInfo ?: return null
        val offered = runCatching { node.actionList.any { it.id == AccessibilityAction.ACTION_SET_PROGRESS.id } }.getOrDefault(false)
        if (!offered || !range.min.isFinite() || !range.max.isFinite() || range.min > range.max) return null
        if (want < range.min - 1e-6 || want > range.max + 1e-6) {
            throw LinkError.failed("That goes from ${AgentPick.format(range.min.toDouble())} to ${AgentPick.format(range.max.toDouble())}")
        }
        val before = range.current
        val args = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, want.toFloat()) }
        if (!runCatching { node.performAction(AccessibilityAction.ACTION_SET_PROGRESS.id, args) }.getOrDefault(false)) return null
        var now = before
        val deadline = SystemClock.uptimeMillis() + PROGRESS_WAIT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            runCatching { node.refresh() }
            now = node.rangeInfo?.current ?: now
            if (abs(now - want) < 1e-3 || now != before) break
            delay(POLL_MS)
        }
        if (now == before && abs(now - want) >= 1e-3) {
            throw LinkError.failed("It stayed at ${AgentPick.format(now.toDouble())}, could not set ${AgentPick.format(want)}")
        }
        return AgentPick.format(now.toDouble())
    }

    /** What a wheel shows: the value at its middle, and the numbers or words of its rows in order. */
    private class Look(val value: String, val rows: List<String>, val count: Int)

    /**
     * Steps the wheel or picker [picker] (its box [l], [t], [r], [b]) to
     * [value] ([AgentPick.Walk]): with its own scroll actions, else by
     * dragging it a row at a time. [name] says which one in an answer;
     * [live] throws once the agent is stopped, checked before every step;
     * [drag] plays a gesture. Returns the value it shows at the end.
     */
    suspend fun wheel(
        picker: AccessibilityNodeInfo,
        l: Int,
        t: Int,
        r: Int,
        b: Int,
        value: String,
        name: String,
        range: AgentRange?,
        live: () -> Unit,
        drag: suspend (Plan) -> Unit,
    ): String {
        val walk = AgentPick.Walk(value, range?.min?.toDouble(), range?.max?.toDouble())
        val began = SystemClock.uptimeMillis()
        val vertical = (b - t) >= (r - l) / 2
        var look = look(picker, vertical) ?: throw LinkError.failed("Can't read what $name shows. Tap or swipe it instead.")
        var dragging = !scrolls(picker)
        var bursts = true
        fun stuck(): Nothing = throw LinkError.failed("$name is at ${look.value}, could not reach $value")
        while (true) {
            live()
            val move = walk.next(look.value, look.rows)
            if (move == AgentPick.Move.DONE) {
                // Looked at again a moment later, in case it was still turning.
                delay(SNAP_MS)
                val again = look(picker, vertical) ?: return look.value
                if (AgentPick.matches(again.value, value)) return again.value
                look = again
                continue
            }
            if (move == AgentPick.Move.STUCK || SystemClock.uptimeMillis() - began > AgentPick.MAX_MS) stuck()
            val forward = move == AgentPick.Move.FORWARD
            var after: Look? = null
            if (!dragging) {
                // Once the way is known, every row left goes in one burst of its own scroll actions, and the wheel is waited on once.
                val sent = scroll(picker, forward, if (bursts) walk.burstRows(look.value) else 1, live)
                if (sent == 1) after = changed(picker, vertical, look.value, STEP_WAIT_MS)
                if (sent > 1) {
                    after = settled(picker, vertical, look.value, value, BURST_WAIT_MS)
                    // A picker that drops the actions sent while it turns moved far less than asked: one action a step from now on.
                    val moved = after?.let { walk.rowsMoved(look.value, it.value) }
                    if (moved != null && moved * 2 < sent) bursts = false
                }
            }
            if (after == null) {
                // Once dragging and the wheel's way is known, several rows go in one drag, at a row's pace.
                val rows = if (dragging) AgentPick.dragRows(walk.rowsLeft(look.value), look.count) else 1
                drag(Plan.Drag(rowDrag(l, t, r, b, vertical, look.count, forward, rows), 0, DRAG_MS * rows))
                after = changed(picker, vertical, look.value, DRAG_WAIT_MS)
                if (after != null && !dragging) {
                    // Its own scroll didn't move it but a drag did: drags from now on, which may go the other way.
                    dragging = true
                    walk.relearn()
                }
            }
            if (after == null) {
                // An end of a wheel that doesn't wrap: the other way, if that is where the value may be.
                if (walk.blocked()) continue
                stuck()
            }
            look = after
        }
    }

    /**
     * A slow drag of [count] rows across the middle of the box: up (or left)
     * to step forward. One row starts at the middle, as it always did; more
     * are centred on it, so the drag stays inside the wheel.
     */
    private fun rowDrag(l: Int, t: Int, r: Int, b: Int, vertical: Boolean, shown: Int, forward: Boolean, count: Int = 1): List<Px> {
        val rows = if (shown > 0) shown else ROWS
        val cx = (l + r) / 2f
        val cy = (t + b) / 2f
        val sign = if (forward) -1f else 1f
        return if (vertical) {
            val move = (b - t).toFloat() / rows * count
            val from = if (count > 1) cy - sign * move / 2 else cy
            listOf(Px(cx, from), Px(cx, from + sign * move))
        } else {
            val move = (r - l).toFloat() / rows * count
            val from = if (count > 1) cx - sign * move / 2 else cx
            listOf(Px(from, cy), Px(from + sign * move, cy))
        }
    }

    /** Whether [node] offers a scroll action of its own. */
    private fun scrolls(node: AccessibilityNodeInfo): Boolean {
        val offered = actions(node)
        return (FORWARD_ACTIONS + BACKWARD_ACTIONS).any { it in offered }
    }

    private val FORWARD_ACTIONS = listOf(
        AccessibilityAction.ACTION_SCROLL_FORWARD.id,
        AccessibilityAction.ACTION_SCROLL_DOWN.id,
        AccessibilityAction.ACTION_SCROLL_RIGHT.id,
    )
    private val BACKWARD_ACTIONS = listOf(
        AccessibilityAction.ACTION_SCROLL_BACKWARD.id,
        AccessibilityAction.ACTION_SCROLL_UP.id,
        AccessibilityAction.ACTION_SCROLL_LEFT.id,
    )

    private fun actions(node: AccessibilityNodeInfo): List<Int> {
        runCatching { node.refresh() }
        return runCatching { node.actionList.map { it.id } }.getOrDefault(emptyList())
    }

    /**
     * Up to [rows] steps with the wheel's own scroll action, forward or back,
     * one right after another: a picker finishes the row it is turning before
     * it starts the next, so each still moves it a row. [live] runs before
     * each, so a Stop ends the burst at once. How many it took: 0 when it has
     * none that way or refused the first, fewer once it refuses one (an end
     * of a wheel that doesn't wrap).
     */
    private fun scroll(node: AccessibilityNodeInfo, forward: Boolean, rows: Int, live: () -> Unit): Int {
        val offered = actions(node)
        val id = (if (forward) FORWARD_ACTIONS else BACKWARD_ACTIONS).firstOrNull { it in offered } ?: return 0
        var sent = 0
        while (sent < rows) {
            live()
            if (!runCatching { node.performAction(id) }.getOrDefault(false)) break
            sent++
        }
        return sent
    }

    /** The wheel once it shows something other than [old], looked for every [POLL_MS] up to [waitMs]; null if it didn't change. */
    private suspend fun changed(picker: AccessibilityNodeInfo, vertical: Boolean, old: String, waitMs: Long): Look? {
        val deadline = SystemClock.uptimeMillis() + waitMs
        while (true) {
            delay(POLL_MS)
            val now = look(picker, vertical)
            if (now != null && now.value != old) return now
            if (SystemClock.uptimeMillis() >= deadline) return null
        }
    }

    /**
     * The wheel after a burst of steps: as soon as it shows [value], else
     * once it has moved off [old] and held still for [STILL_MS] (the last row
     * may still be turning a moment after the one before it shows), looked
     * at every [POLL_MS] up to [waitMs]. What it shows by then if it moved
     * at all, else null.
     */
    private suspend fun settled(picker: AccessibilityNodeInfo, vertical: Boolean, old: String, value: String, waitMs: Long): Look? {
        val deadline = SystemClock.uptimeMillis() + waitMs
        var last: Look? = null
        var since = 0L
        while (true) {
            delay(POLL_MS)
            val now = look(picker, vertical)
            val at = SystemClock.uptimeMillis()
            if (now != null && now.value != old) {
                if (AgentPick.matches(now.value, value)) return now
                if (now.value != last?.value) {
                    last = now
                    since = at
                } else if (at - since >= STILL_MS) {
                    return now
                }
            }
            if (at >= deadline) return last
        }
    }

    /**
     * What [picker] shows: its own text; else the row nearest its middle
     * (text, else description) among the views inside it; else its own
     * description (often a name such as "hour", so last).
     */
    private fun look(picker: AccessibilityNodeInfo, vertical: Boolean): Look? {
        if (!runCatching { picker.refresh() }.getOrDefault(false)) return null
        val box = Rect()
        picker.getBoundsInScreen(box)
        val middle = if (vertical) box.centerY() else box.centerX()
        val rows = ArrayList<Pair<Int, String>>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        for (c in picker.childCount - 1 downTo 0) runCatching { picker.getChild(c) }.getOrNull()?.let { stack.addLast(it) }
        var looked = 0
        try {
            while (stack.isNotEmpty() && looked++ < MAX_LOOK) {
                val info = stack.removeAt(stack.lastIndex)
                try {
                    if (!info.isVisibleToUser || AgentScreen.isPassword(info)) continue
                    val words = (info.text ?: info.contentDescription)?.toString()?.trim().orEmpty()
                    if (words.isNotEmpty()) {
                        val at = Rect().also { info.getBoundsInScreen(it) }
                        rows += (if (vertical) at.centerY() else at.centerX()) to words
                    } else {
                        for (c in info.childCount - 1 downTo 0) runCatching { info.getChild(c) }.getOrNull()?.let { stack.addLast(it) }
                    }
                } finally {
                    info.release()
                }
            }
        } finally {
            stack.forEach { it.release() }
        }
        rows.sortBy { it.first }
        val own = picker.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val centre = rows.minByOrNull { abs(it.first - middle) }?.second
        val value = own ?: centre ?: picker.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return Look(value, rows.map { it.second }, rows.size)
    }
}

package com.vkpdeveloper.ftw.link

import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.AgentActivityRules.Doing

/**
 * The live side of the "X is using your phone" notification: which agent
 * acts, what it does now in one word, and what it did lately. With Show agent
 * activity on (the default), [AgentNotices] makes it an Android 16 Live Update,
 * a chip in the status bar with the agent's mark and that word ("Tapping",
 * "Needs you"), and on older Android the mark still shows in the status bar.
 * Off, the notification stays as it always was: quiet, with Stop, and nothing
 * here is kept or posted. Updates come at most every [AgentActivityRules.UPDATE_MS].
 */
internal object AgentActivity {
    /** One computer's agents, while its notification shows. */
    private class Computer(var computer: String, var agents: List<String>) {
        val startedAt = System.currentTimeMillis()
        var agent: String? = null
        var doing: Doing? = null
        var lastAt = 0L
        val recent = ArrayDeque<String>()
        /** Swiped away once: it comes back for Stop, without the chip, until these agents are done. */
        var chipHidden = false
    }

    /** What [AgentNotices] puts in the notification. */
    class Live(val icon: Icon, val chip: String?, val text: String, val lines: List<String>, val startedAt: Long)

    private val lock = Any()
    private val computers = HashMap<String, Computer>()
    /** The mark the computer sent at `agent.start`, by agent name. */
    private val marks = HashMap<String, String>()
    /** Questions waiting for Allow or Don't allow. */
    private var asking = 0
    /** A step is the person's ([AgentNotices.handOff]) until it ends or the agent acts again. */
    private var stepShown = false
    private var lastPost = 0L
    @Volatile private var appContext: Context? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val flush = Runnable { flush() }
    private val idle = Runnable { flush() }
    private val letterIcons = HashMap<String, Icon>()

    /** Show agent activity, in Settings > Computers > Control from computers. */
    fun enabled(context: Context): Boolean = Prefs(context).agentActivity

    /** Whether Android lets CalmOS show Live Updates (Android 16+; the person can turn them off for an app). */
    fun liveUpdatesAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return true
        return runCatching { context.getSystemService(NotificationManager::class.java).canPostPromotedNotifications() }.getOrDefault(true)
    }

    /** `agent.start`: the computer's id for which agent this is, for its mark. */
    fun started(agent: String, app: String?) {
        val id = app?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it.length <= 20 } ?: return
        synchronized(lock) { marks[agent] = id }
    }

    /** [agent] on [fingerprint]'s computer is [doing] it, in the app [pkg] (or on [what], such as "notifications"). */
    fun did(context: Context, fingerprint: String, agent: String, doing: Doing?, pkg: String? = null, what: String? = null) {
        if (doing == null) return
        val app = context.applicationContext
        if (!enabled(app)) return
        val target = what ?: pkg?.takeIf { it.isNotEmpty() && it != "android" }?.let { AgentScreen.appLabel(app, it) }
        synchronized(lock) {
            val computer = computers[fingerprint] ?: return
            computer.agent = agent
            computer.doing = doing
            computer.lastAt = SystemClock.uptimeMillis()
            AgentActivityRules.remember(computer.recent, doing.line(target))
            // Acting again means a step handed to the person is behind it.
            if (doing != Doing.WAITING) stepShown = false
        }
        schedule(app)
    }

    /** A question for the person is up ([on]) or answered. */
    fun asking(context: Context, on: Boolean) {
        synchronized(lock) { asking = (asking + if (on) 1 else -1).coerceAtLeast(0) }
        schedule(context.applicationContext, now = true)
    }

    /** A step that is the person's was handed over ([on]) or ended. */
    fun step(context: Context, on: Boolean) {
        synchronized(lock) { stepShown = on }
        schedule(context.applicationContext, now = true)
    }

    /** An agent request ended: once none comes for a while, the chip says Working. */
    fun requestEnded() {
        if (appContext == null) return
        main.removeCallbacks(idle)
        main.postDelayed(idle, AgentActivityRules.IDLE_MS + 50)
    }

    /** The person swiped the notification away: it comes back for Stop, but quiet, without the chip. */
    fun dismissed(fingerprint: String) {
        synchronized(lock) { computers[fingerprint]?.chipHidden = true }
    }

    /** Show agent activity was turned on or off: every notification shows it, or stops. */
    fun settingChanged(context: Context) {
        val app = context.applicationContext
        val shown = synchronized(lock) { computers.map { (fp, c) -> Triple(fp, c.computer, c.agents) } }
        shown.forEach { (fp, computer, agents) -> AgentNotices.showSession(app, fp, computer, agents) }
    }

    /**
     * For [AgentNotices.showSession]: what its notification shows now, or null
     * with Show agent activity off. Keeps [fingerprint]'s computer while it has agents.
     */
    fun live(context: Context, fingerprint: String, computer: String, agents: List<String>): Live? {
        val app = context.applicationContext
        appContext = app
        if (!enabled(app)) {
            synchronized(lock) { computers.remove(fingerprint) }
            return null
        }
        val now = SystemClock.uptimeMillis()
        val view = synchronized(lock) {
            val c = computers.getOrPut(fingerprint) { Computer(computer, agents) }
            c.computer = computer
            c.agents = agents
            val agent = c.agent?.takeIf { it in agents } ?: agents.last()
            val needsYou = asking > 0 || stepShown
            val chip = AgentActivityRules.chip(needsYou, c.doing, LinkAgent.busy, now - c.lastAt)
            val text = when {
                needsYou -> if (asking > 0) "Waiting for your OK" else "Waiting for you to finish a step"
                else -> c.recent.firstOrNull() ?: "Starting"
            }
            ViewOf(agent, marks[agent], chip.takeIf { !c.chipHidden }, text, c.recent.toList(), c.startedAt)
        }
        lastPost = now
        return Live(icon(app, view.agent, view.mark), view.chip, view.text, view.lines, view.startedAt)
    }

    private class ViewOf(val agent: String, val mark: String?, val chip: String?, val text: String, val lines: List<String>, val startedAt: Long)

    fun ended(fingerprint: String) {
        synchronized(lock) {
            computers.remove(fingerprint)
            if (computers.isEmpty()) {
                asking = 0
                stepShown = false
            }
        }
    }

    private fun schedule(context: Context, now: Boolean = false) {
        appContext = context
        if (synchronized(lock) { computers.isEmpty() }) return
        val wait = if (now) 0L else (lastPost + AgentActivityRules.UPDATE_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        main.removeCallbacks(flush)
        main.postDelayed(flush, wait)
    }

    private fun flush() {
        val context = appContext ?: return
        val shown = synchronized(lock) { computers.map { (fp, c) -> Triple(fp, c.computer, c.agents) } }
        shown.forEach { (fp, computer, agents) -> AgentNotices.showSession(context, fp, computer, agents) }
    }

    /** The agent's mark, or its first letters drawn, or the computer icon for an agent with no name. */
    private fun icon(context: Context, agent: String, sent: String?): Icon {
        val mark = AgentActivityRules.mark(sent, agent)
        val res = when (mark) {
            "claude" -> R.drawable.ic_agent_claude
            "codex" -> R.drawable.ic_agent_codex
            "opencode" -> R.drawable.ic_agent_opencode
            "antigravity" -> R.drawable.ic_agent_antigravity
            "cursor" -> R.drawable.ic_agent_cursor
            "copilot" -> R.drawable.ic_agent_copilot
            "windsurf" -> R.drawable.ic_agent_devin
            "zed" -> R.drawable.ic_agent_zed
            "cline" -> R.drawable.ic_agent_cline
            "goose" -> R.drawable.ic_agent_goose
            "amp" -> R.drawable.ic_agent_amp
            "kiro" -> R.drawable.ic_agent_kiro
            "pi" -> R.drawable.ic_agent_pi
            else -> null
        }
        if (res != null) return Icon.createWithResource(context, res)
        val letters = AgentActivityRules.letters(agent) ?: return Icon.createWithResource(context, R.drawable.ic_computer_tile)
        return synchronized(letterIcons) { letterIcons.getOrPut(letters) { Icon.createWithBitmap(drawLetters(letters)) } }
    }

    /** White letters on nothing, as a status bar icon: Android draws only their shape. */
    private fun drawLetters(letters: String): Bitmap {
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = if (letters.length > 1) 64f else 84f
        }
        val width = paint.measureText(letters)
        if (width > size) paint.textSize *= size / width
        val y = size / 2f - (paint.descent() + paint.ascent()) / 2f
        Canvas(bitmap).drawText(letters, size / 2f, y, paint)
        return bitmap
    }
}

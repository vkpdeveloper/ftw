package com.vkpdeveloper.ftw.link

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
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
import android.provider.Settings
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.AgentActivityRules.Doing

/**
 * The live side of the "X is using your phone" notification: which agent
 * acts, what it does now in one word, and what it did lately. With Show agent
 * activity on (the default), [AgentNotices] makes it an Android 16 Live Update,
 * a chip in the status bar with the agent's mark and that word ("Tapping",
 * "Needs you"), and on older Android the mark still shows in the status bar.
 * Off, the notification stays as it always was: quiet, with Stop, and no
 * action is kept or posted; only which computers have agents is. Updates come at most every [AgentActivityRules.UPDATE_MS].
 */
internal object AgentActivity {
    /** One computer's agents, while its notification shows; kept with the setting off too, so turning it on shows them at once. */
    private class Computer(var computer: String, var agents: List<String>) {
        val startedAt = System.currentTimeMillis()
        var agent: String? = null
        var doing: Doing? = null
        var lastAt = 0L
        val recent = ArrayDeque<String>()
        /** Requests from this computer under way now. */
        var calls = 0
        /** The one look at whether its requests stopped ([requestEnded]), and when it is due, by uptime. */
        val idleCheck = Runnable { refreshAll() }
        var checkAt = 0L
        /** Swiped away once: it comes back for Stop, without the chip, until these agents are done. */
        var chipHidden = false
    }

    /** What [AgentNotices] puts in the notification. [mark] says which icon [icon] is, since two Icons can't be compared. */
    class Live(val icon: Icon, val mark: String, val chip: String?, val text: String, val lines: List<String>, val startedAt: Long)

    private val lock = Any()
    private val computers = HashMap<String, Computer>()
    /** The mark each computer sent at `agent.start`, by computer and agent name. */
    private val marks = HashMap<Pair<String, String>, String>()
    /** Questions waiting for Allow or Don't allow. */
    private var asking = 0
    /** A step is the person's ([AgentNotices.handOff]) until it ends or the agent acts again; reading the screen meanwhile keeps it theirs. */
    private var stepShown = false
    private var lastPost = 0L
    @Volatile private var appContext: Context? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val flush = Runnable { refreshAll() }
    private val letterIcons = HashMap<String, Icon>()

    /** Show agent activity, in Settings > Computers > Control from computers. */
    fun enabled(context: Context): Boolean = Prefs(context).agentActivity

    /** Whether Android lets CalmOS show Live Updates (Android 16+; the person can turn them off for an app). */
    fun liveUpdatesAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return true
        return runCatching { context.getSystemService(NotificationManager::class.java).canPostPromotedNotifications() }.getOrDefault(true)
    }

    /**
     * Whether the status bar chip is known to be kept off: Android's Live
     * updates setting for CalmOS is off, or Android allowed it but the last
     * agent notification still wasn't shown as one ([Prefs.liveUpdatesRefused]),
     * which is how OxygenOS's own "Show Live Updates on Live Alerts" switch
     * shows. False before Android 16, where there's no chip to turn on.
     */
    fun liveUpdatesOff(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        return !liveUpdatesAllowed(context) || Prefs(context).liveUpdatesRefused
    }

    /**
     * Where to turn Live updates on for CalmOS: Android 16's Live updates page
     * for it where the phone has one, else CalmOS's notification settings,
     * where OxygenOS keeps its "Show Live Updates on Live Alerts" switch.
     */
    fun liveUpdatesSettings(context: Context): Intent {
        val promotion = Intent(LIVE_UPDATES_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        val page = if (runCatching { promotion.resolveActivity(context.packageManager) }.getOrNull() != null) promotion
        else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        return page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Whether the phone has Android 16's Live updates page, so it shows Live updates at all. */
    fun liveUpdatesPageExists(context: Context): Boolean =
        runCatching { Intent(LIVE_UPDATES_SETTINGS).resolveActivity(context.packageManager) }.getOrNull() != null

    /**
     * Opens [liveUpdatesSettings]. The person may now turn the switch on, so
     * the chip is taken as allowed until the next agent notification says
     * otherwise, and the one-time notice goes.
     */
    fun openLiveUpdatesSettings(context: Context) {
        Prefs(context).liveUpdatesRefused = false
        AgentNotices.cancelLivePrompt(context)
        val opened = runCatching { context.startActivity(liveUpdatesSettings(context)) }.isSuccess
        if (!opened) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    /** Android 16's page for an app's Live updates (Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS). */
    const val LIVE_UPDATES_SETTINGS = "android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS"

    /** `agent.start` from [fingerprint]'s computer: its id for which agent this is, for its mark; none forgets an older one. */
    fun started(fingerprint: String, agent: String, app: String?) {
        val id = app?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it.length <= 20 }
        synchronized(lock) {
            if (id == null) marks.remove(fingerprint to agent) else marks[fingerprint to agent] = id
        }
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
            // Acting again means a step handed to the person is behind it; looking or waiting does not.
            if (doing !in WATCHING) stepShown = false
        }
        schedule(app)
    }

    /** A question for the person is up ([on]) or answered. */
    fun asking(context: Context, on: Boolean) {
        synchronized(lock) { asking = (asking + if (on) 1 else -1).coerceAtLeast(0) }
        AgentPointer.asking(on)
        schedule(context.applicationContext, now = true)
    }

    /** A step that is the person's was handed over ([on]) or ended. */
    fun step(context: Context, on: Boolean) {
        synchronized(lock) { stepShown = on }
        AgentPointer.step(on)
        schedule(context.applicationContext, now = true)
    }

    /**
     * A request from [fingerprint]'s computer began. Returns what to pass to [requestEnded], so the end counts against
     * the same entry even if that computer's notification ended and started again meanwhile; null when none is tracked.
     */
    fun requestBegan(fingerprint: String): Any? =
        synchronized(lock) { computers[fingerprint]?.also { it.calls++ } }

    /** A request ended ([request] from [requestBegan]): once none comes from that computer for a while, its chip says Working. */
    fun requestEnded(request: Any?) {
        val computer = synchronized(lock) {
            (request as? Computer)?.also { it.calls = (it.calls - 1).coerceAtLeast(0) }?.takeIf { computers.containsValue(it) }
        }
        val context = appContext ?: return
        if (!enabled(context)) return
        val now = SystemClock.uptimeMillis()
        val due = now + AgentActivityRules.IDLE_MS + 50
        if (computer == null) {
            // Its notification started or ended during the request, so there is no entry to keep the check on.
            main.postAtTime({ refreshAll() }, due)
            return
        }
        // One check per computer, so another computer's requests never put this one's off.
        synchronized(lock) {
            if (AgentActivityRules.checkStands(computer.checkAt, computer.lastAt, now)) return
            computer.checkAt = due
            main.removeCallbacks(computer.idleCheck)
            main.postAtTime(computer.idleCheck, due)
        }
    }

    /** The person swiped the notification away: it comes back for Stop, but quiet, without the chip. */
    fun dismissed(fingerprint: String) {
        synchronized(lock) { computers[fingerprint]?.chipHidden = true }
    }

    /** Show agent activity was turned on or off: every notification shows it, or stops. */
    fun settingChanged(context: Context) {
        appContext = context.applicationContext
        // With activity off there's no chip, so no notice to turn it on.
        if (!enabled(context)) AgentNotices.cancelLivePrompt(context)
        main.removeCallbacks(flush)
        main.post(flush)
    }

    /** For [AgentNotices.refreshSession]: [fingerprint]'s computer and agents, or null once its notification ended. */
    fun tracked(fingerprint: String): Pair<String, List<String>>? =
        synchronized(lock) { computers[fingerprint]?.let { it.computer to it.agents } }

    /**
     * For [AgentNotices.showSession]: what its notification shows now, or null
     * with Show agent activity off. Keeps [fingerprint]'s computer while it has agents.
     */
    fun live(context: Context, fingerprint: String, computer: String, agents: List<String>): Live? {
        val app = context.applicationContext
        appContext = app
        val on = enabled(app)
        val now = SystemClock.uptimeMillis()
        val view = synchronized(lock) {
            val c = computers.getOrPut(fingerprint) { Computer(computer, agents) }
            c.computer = computer
            c.agents = agents
            if (!on) return null
            val agent = c.agent?.takeIf { it in agents } ?: agents.last()
            val needsYou = asking > 0 || stepShown
            val chip = AgentActivityRules.chip(needsYou, c.doing, c.calls > 0, now - c.lastAt)
            val text = when {
                needsYou -> if (asking > 0) "Waiting for your OK" else "Waiting for you to finish a step"
                else -> c.recent.firstOrNull() ?: "Starting"
            }
            ViewOf(agent, marks[fingerprint to agent], chip.takeIf { !c.chipHidden }, text, c.recent.toList(), c.startedAt)
        }
        lastPost = now
        return Live(icon(app, view.agent, view.mark), "${view.agent}/${view.mark}", view.chip, view.text, view.lines, view.startedAt)
    }

    private class ViewOf(val agent: String, val mark: String?, val chip: String?, val text: String, val lines: List<String>, val startedAt: Long)

    fun ended(fingerprint: String) {
        synchronized(lock) {
            computers.remove(fingerprint)
            marks.keys.removeAll { it.first == fingerprint }
            if (computers.isEmpty()) {
                asking = 0
                stepShown = false
            }
        }
    }

    /** The mark [agent] on [fingerprint]'s computer goes by, for [AgentPointer]'s colour; null for an agent with no known mark. */
    fun markOf(fingerprint: String, agent: String): String? =
        AgentActivityRules.mark(synchronized(lock) { marks[fingerprint to agent] }, agent)

    private fun schedule(context: Context, now: Boolean = false) {
        appContext = context
        if (!enabled(context) || synchronized(lock) { computers.isEmpty() }) return
        val wait = if (now) 0L else (lastPost + AgentActivityRules.UPDATE_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        main.removeCallbacks(flush)
        main.postDelayed(flush, wait)
    }

    /** Reposts every computer's notification; one that ended meanwhile stays gone ([AgentNotices.refreshSession]). */
    private fun refreshAll() {
        val context = appContext ?: return
        val shown = synchronized(lock) { computers.keys.toList() }
        shown.forEach { AgentNotices.refreshSession(context, it) }
    }

    /** What only looks or waits: a step handed to the person stays theirs through these. */
    private val WATCHING = setOf(Doing.READING, Doing.LOOKING, Doing.WAITING)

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

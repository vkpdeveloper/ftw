package com.vkpdeveloper.ftw.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationManagerCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The phone's side of agent control, in notifications: one per computer
 * while its agents use the phone, naming them, with Stop; a heads-up for
 * each question that needs the person's OK, with Allow and Don't allow; and
 * one when a step is the person's to do. Its
 * buttons go to [AgentReceiver], which no other app can reach.
 */
internal object AgentNotices {
    private const val SESSION_CHANNEL = "agent_sessions"
    private const val ASK_CHANNEL = "agent_requests"
    /**
     * The same notification with Show agent activity on, at high importance
     * and silent: Android ranks it above default ones, so when several Live
     * Updates are up (a screen recording, a timer, another app's), the
     * agent's is the one the status bar picks first. A channel's importance
     * can't be raised once made, hence a channel of its own.
     */
    private const val LIVE_CHANNEL = "agent_live"
    private const val SESSION_ID = 7_410
    private const val SESSION_TAG = "agent:"
    private const val ASK_TAG = "agent-ask"
    private const val STEP_TAG = "agent-step"
    private const val STEP_ID = 7_411
    private const val LIVE_PROMPT_TAG = "agent-live-off"
    private const val LIVE_PROMPT_ID = 7_412

    const val ALLOW = "com.vkpdeveloper.ftw.agent.ALLOW"
    const val DENY = "com.vkpdeveloper.ftw.agent.DENY"
    const val STOP = "com.vkpdeveloper.ftw.agent.STOP"
    const val SHOW = "com.vkpdeveloper.ftw.agent.SHOW"
    const val STEP_DONE = "com.vkpdeveloper.ftw.agent.STEP_DONE"
    const val STEP_CANCEL = "com.vkpdeveloper.ftw.agent.STEP_CANCEL"
    /** A background run's hand-off tapped: its app comes onto the person's screen ([DevDisplay.showFromNotification]). */
    const val HIDDEN_SHOW = "com.vkpdeveloper.ftw.agent.HIDDEN_SHOW"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(SESSION_CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(SESSION_CHANNEL, "AI agents using the phone", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                },
            )
        }
        if (nm.getNotificationChannel(LIVE_CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(LIVE_CHANNEL, "AI agent status", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "What an agent is doing on the phone, in the status bar"
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                },
            )
        }
        if (nm.getNotificationChannel(ASK_CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(ASK_CHANNEL, "AI agent requests", NotificationManager.IMPORTANCE_HIGH).apply { setShowBadge(false) },
            )
        }
    }

    /**
     * Whether both notifications can show. Agents need them: the person sees
     * who uses the phone and stops it there, and says yes there.
     */
    fun canNotify(context: Context): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return listOf(SESSION_CHANNEL, ASK_CHANNEL).all { id ->
            val channel = nm.getNotificationChannel(id)
            channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
        }
    }

    private fun intent(context: Context, action: String, key: String): PendingIntent {
        val intent = Intent(context, AgentReceiver::class.java)
            .setAction(action)
            // The key in the data keeps each computer's and each question's buttons apart.
            .setData(Uri.Builder().scheme("calmos-agent").authority("a").appendPath(key).build())
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * "Claude Code is using your phone" for [fingerprint]'s computer, or
     * nothing once [agents] is empty. With Show agent activity on, it also
     * says what the agent does now and did lately ([AgentActivity]), and on
     * Android 16 it asks to be a Live Update: a status bar chip with the
     * agent's mark and one word. Android, or the person in its settings, may
     * still keep the chip from showing; the notification shows either way.
     * Nothing is posted while the one on the phone already says the same.
     */
    fun showSession(context: Context, fingerprint: String, computer: String, agents: List<String>): Unit = synchronized(sessionLock) {
        if (agents.isEmpty()) return cancelSession(context, fingerprint)
        ensureChannels(context)
        val text = AgentRules.sessionText(computer)
        val title = AgentRules.sessionTitle(agents)
        val live = AgentActivity.live(context, fingerprint, computer, agents)
        val channel = if (live != null && liveChannelOn(context)) LIVE_CHANNEL else SESSION_CHANNEL
        val content = listOf(channel, title, text, live?.mark, live?.chip, live?.text, live?.startedAt, live?.lines).joinToString("\n")
        // The Live Updates check reads how Android took a fresh post, so one goes out whenever it is due.
        val checkDue = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && live?.chip != null && liveCheckDue()
        if (!checkDue && shownContent(context, fingerprint) == content) return
        val builder = sessionBuilder(context, fingerprint, title, live, channel)
            .addExtras(Bundle().apply { putString(EXTRA_CONTENT, content) })
        if (live == null) {
            builder.setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
        } else {
            val big = (listOf(live.text) + live.lines.filter { it != live.text } + text).distinct().joinToString("\n")
            builder.setContentText(live.text).setStyle(Notification.BigTextStyle().bigText(big))
            // On the lock screen: who and what, without the apps it was in.
            builder.setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(sessionBuilder(context, fingerprint, title, live, channel).setContentText(text).build())
        }
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(SESSION_TAG + fingerprint, SESSION_ID, builder.build())
        }
        if (live?.chip != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) checkLiveUpdates(context, fingerprint)
    }

    /**
     * What [fingerprint]'s notification on the phone says ([EXTRA_CONTENT]), or
     * null when it isn't up or can't be read, and then it is posted. Asked of
     * Android rather than remembered from the last post: one the person swiped
     * away is gone from its list, and when it drops an update for coming too
     * fast, the list still has the one before.
     */
    private fun shownContent(context: Context, fingerprint: String): String? = runCatching {
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.tag == SESSION_TAG + fingerprint && it.id == SESSION_ID }
            ?.notification?.extras?.getString(EXTRA_CONTENT)
    }.getOrNull()

    /** When the last check of whether Android showed the agent's notification as a Live Update ran. */
    @Volatile private var lastLiveCheck = 0L
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /**
     * A moment after an agent notification asked to be a Live Update, looks
     * at whether Android made it one. Android's own setting for CalmOS says
     * so directly; a phone's own switch (OxygenOS's "Show Live Updates on Live
     * Alerts") shows only in the result: the notification qualifies but
     * wasn't promoted. That's kept for Settings ([Prefs.liveUpdatesRefused]),
     * and the first time the chip is kept off, one notice says how to turn it
     * on. At most once a minute.
     */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun checkLiveUpdates(context: Context, fingerprint: String) {
        if (!liveCheckDue()) return
        lastLiveCheck = SystemClock.elapsedRealtime()
        val app = context.applicationContext
        main.postDelayed({ runCatching { decideLiveUpdates(app, fingerprint) } }, LIVE_CHECK_DELAY_MS)
    }

    private fun liveCheckDue(): Boolean =
        lastLiveCheck == 0L || SystemClock.elapsedRealtime() - lastLiveCheck >= LIVE_CHECK_EVERY_MS

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun decideLiveUpdates(context: Context, fingerprint: String) {
        val prefs = Prefs(context)
        if (!prefs.agentActivity) return
        // A phone without Android's Live updates page doesn't promote at all; nothing to turn on there.
        if (!AgentActivity.liveUpdatesPageExists(context)) return
        val off = if (!AgentActivity.liveUpdatesAllowed(context)) {
            true
        } else {
            val ours = context.getSystemService(NotificationManager::class.java).activeNotifications
                .firstOrNull { it.tag == SESSION_TAG + fingerprint && it.id == SESSION_ID }?.notification
            // Gone, or not asking to be one this time: nothing to tell, look again later.
            if (ours == null || !ours.extras.getBoolean(EXTRA_REQUEST_PROMOTED_ONGOING)) {
                lastLiveCheck = 0L
                return
            }
            // Android never promotes from a channel the person minimized; that isn't the Live updates switch.
            val importance = context.getSystemService(NotificationManager::class.java)
                .getNotificationChannel(ours.channelId)?.importance ?: NotificationManager.IMPORTANCE_DEFAULT
            if (importance <= NotificationManager.IMPORTANCE_MIN || !ours.hasPromotableCharacteristics()) return
            val refused = ours.flags and Notification.FLAG_PROMOTED_ONGOING == 0
            prefs.liveUpdatesRefused = refused
            refused
        }
        if (!off || prefs.liveUpdatesPromptDone) {
            if (!off) prefs.liveUpdatesPromptDone = true
            return
        }
        // Used up only once it can actually show; otherwise the next agent session tries again.
        if (postLivePrompt(context)) prefs.liveUpdatesPromptDone = true
    }

    /**
     * The one-time notice: Live updates are off, with Turn on. On the live
     * channel, or the agents' usual one if the person turned that off; false
     * when neither can show it, so it isn't counted as shown.
     */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun postLivePrompt(context: Context): Boolean {
        ensureChannels(context)
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val channel = if (liveChannelOn(context)) LIVE_CHANNEL else SESSION_CHANNEL
        val usual = context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(SESSION_CHANNEL)
        if (channel == SESSION_CHANNEL && usual?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val open = PendingIntent.getActivity(
            context,
            LIVE_PROMPT_ID,
            AgentActivity.liveUpdatesSettings(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = "Turn them on to see what an agent is doing in the status bar. On OnePlus phones the switch is " +
            "called Show Live Updates on Live Alerts."
        val notification = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle("Live updates are off for CalmOS")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_RECOMMENDATION)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(LIVE_PROMPT_TIMEOUT_MS)
            .addAction(action(context, "Turn on", open, unlock = false))
            .build()
        return runCatching {
            context.getSystemService(NotificationManager::class.java).notify(LIVE_PROMPT_TAG, LIVE_PROMPT_ID, notification)
        }.isSuccess
    }

    /** Takes the "Live updates are off" notice away: turned on, or Show agent activity turned off. */
    fun cancelLivePrompt(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(LIVE_PROMPT_TAG, LIVE_PROMPT_ID) }
    }

    private const val LIVE_CHECK_DELAY_MS = 1_500L
    private const val LIVE_CHECK_EVERY_MS = 60_000L
    private const val LIVE_PROMPT_TIMEOUT_MS = 60 * 60_000L

    /** The live channel, unless the person turned it off: the agent's notification with Stop has to show either way. */
    private fun liveChannelOn(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        val channel = nm.getNotificationChannel(LIVE_CHANNEL) ?: return false
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    /**
     * Reposts [fingerprint]'s notification with what its agents do now, unless
     * it ended meanwhile: posting, refreshing and ending take turns, so a
     * refresh never brings back a notification for agents that are done.
     */
    fun refreshSession(context: Context, fingerprint: String): Unit = synchronized(sessionLock) {
        val (computer, agents) = AgentActivity.tracked(fingerprint) ?: return
        showSession(context, fingerprint, computer, agents)
    }

    /** Posting, refreshing and ending a session's notification happen one at a time. */
    private val sessionLock = Any()

    /** Android's flag for asking that a notification become a Live Update (public in the SDK from API 37). */
    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    /** All that a session's notification was made from, kept in it for [shownContent]. */
    private const val EXTRA_CONTENT = "com.vkpdeveloper.ftw.agent.CONTENT"

    @Suppress("DEPRECATION")
    private fun sessionBuilder(context: Context, fingerprint: String, title: String, live: AgentActivity.Live?, channel: String): Notification.Builder {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, channel)
        } else {
            Notification.Builder(context).setPriority(Notification.PRIORITY_DEFAULT)
        }
        // Ranked above other ongoing notifications where Android still weighs it, as on Android 16's status bar chips.
        if (live != null) builder.setPriority(Notification.PRIORITY_MAX)
        builder
            .setContentTitle(title)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // Swiped away (Android 14+ allows it): it comes back while the agents are there.
            .setDeleteIntent(intent(context, SHOW, fingerprint))
            .addAction(action(context, "Stop", intent(context, STOP, fingerprint), unlock = false))
        if (live == null) {
            builder.setSmallIcon(R.drawable.ic_computer_tile).setShowWhen(false)
        } else {
            // How long the agents have been at it, in the notification's header.
            builder.setSmallIcon(live.icon).setWhen(live.startedAt).setShowWhen(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && live.chip != null) {
                builder.setShortCriticalText(live.chip)
                builder.addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setAllowSystemGeneratedContextualActions(false)
        return builder
    }

    fun cancelSession(context: Context, fingerprint: String): Unit = synchronized(sessionLock) {
        AgentActivity.ended(fingerprint)
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(SESSION_TAG + fingerprint, SESSION_ID) }
    }

    /**
     * A question with Allow and Don't allow, gone after [timeoutMs]. Tapping
     * it opens nothing; swiping it away is a no. On the lock screen it shows
     * no details, and Allow asks for the unlock first (Android 12+). False
     * when it could not be shown.
     */
    fun ask(context: Context, id: Int, title: String, text: String, timeoutMs: Long): Boolean {
        ensureChannels(context)
        val key = id.toString()
        val builder = builder(context)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setShowWhen(true)
            .setAutoCancel(false)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                builder(context)
                    .setSmallIcon(R.drawable.ic_computer_tile)
                    .setContentTitle("An AI agent is asking for your OK")
                    .setContentText("Unlock the phone to answer.")
                    .build(),
            )
            .setDeleteIntent(intent(context, DENY, key))
            .addAction(action(context, "Allow", intent(context, ALLOW, key), unlock = true))
            .addAction(action(context, "Don't allow", intent(context, DENY, key), unlock = false))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setTimeoutAfter(timeoutMs)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setAllowSystemGeneratedContextualActions(false)
        return runCatching {
            context.getSystemService(NotificationManager::class.java).notify(ASK_TAG, id, builder.build())
        }.isSuccess
    }

    /**
     * A heads-up that a step is the person's: what it is and where. Tapping
     * it brings [pkg] to the front, where the step waits. Done and Cancel end
     * hand-off [id] for the agent waiting on it.
     */
    fun handOff(context: Context, pkg: String, title: String, text: String, id: Int?) {
        // On a background run's hidden display, a tap brings the app onto the person's screen, where they can do the step.
        DevDisplay.hiddenId()?.let { display ->
            handOff(context, title, "$text Tap to bring it onto your screen.", intent(context, HIDDEN_SHOW, display.toString()), id)
            return
        }
        val launch = runCatching { context.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
        handOff(context, title, text, launch?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }, id)
    }

    /** As above, with [open] as what a tap does. */
    fun handOff(context: Context, title: String, text: String, open: PendingIntent?, id: Int?) {
        ensureChannels(context)
        val builder = builder(context)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setShowWhen(true)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                builder(context)
                    .setSmallIcon(R.drawable.ic_computer_tile)
                    .setContentTitle("An AI agent needs you on the phone")
                    .setContentText("Unlock the phone to see what.")
                    .build(),
            )
        open?.let(builder::setContentIntent)
        if (id != null) {
            builder.addAction(action(context, "Done", intent(context, STEP_DONE, id.toString()), unlock = false))
            builder.addAction(action(context, "Cancel", intent(context, STEP_CANCEL, id.toString()), unlock = false))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setAllowSystemGeneratedContextualActions(false)
        runCatching { context.getSystemService(NotificationManager::class.java).notify(STEP_TAG, STEP_ID, builder.build()) }
        AgentActivity.step(context, true)
    }

    fun cancelStep(context: Context) {
        AgentActivity.step(context, false)
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(STEP_TAG, STEP_ID) }
    }

    fun cancelAsk(context: Context, id: Int) {
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(ASK_TAG, id) }
    }

    @Suppress("DEPRECATION")
    private fun builder(context: Context): Notification.Builder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, ASK_CHANNEL)
        } else {
            // Before channels, a heads-up needs high priority and a sound or vibration.
            Notification.Builder(context).setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL)
        }

    private fun action(context: Context, title: String, intent: PendingIntent, unlock: Boolean): Notification.Action {
        val builder = Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_computer_tile), title, intent)
        if (unlock && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAuthenticationRequired(true)
        return builder.build()
    }
}

/** The buttons of [AgentNotices]: Allow, Don't allow, Stop, a step's Done and Cancel, and putting a swiped-away notification back. */
class AgentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.data?.lastPathSegment ?: return
        val app = context.applicationContext
        when (intent.action) {
            AgentNotices.ALLOW -> key.toIntOrNull()?.let { LinkAgent.answer(it, true) }
            AgentNotices.DENY -> key.toIntOrNull()?.let { LinkAgent.answer(it, false) }
            AgentNotices.STOP -> LinkAgent.stopFromPhone(app, key)
            AgentNotices.SHOW -> {
                AgentActivity.dismissed(key)
                LinkAgent.showAgain(app, key)
            }
            AgentNotices.STEP_DONE, AgentNotices.STEP_CANCEL -> key.toIntOrNull()?.let {
                AgentWait.answer(it, done = intent.action == AgentNotices.STEP_DONE)
                AgentNotices.cancelStep(app)
            }
            AgentNotices.HIDDEN_SHOW -> key.toIntOrNull()?.let { display ->
                val pending = goAsync()
                Link.scope.launch {
                    try {
                        if (!DevDisplay.showFromNotification(app, display)) {
                            withContext(Dispatchers.Main) {
                                android.widget.Toast.makeText(app, "CalmOS couldn't bring the app onto your screen. The agent can try again.", android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}

package com.vkpdeveloper.ftw.link

/**
 * The Stops pressed on the phone, per computer (fingerprint), in memory only.
 *
 * A call takes a look as it begins ([begin]) and again as it ends ([endedByStop]).
 * Both looks and [stop] run under one lock, so a Stop is always either before a
 * call began (the agent hears it once, within [AgentRules.STOP_NOTICE_MS]) or
 * during it (the call ends stopped), never missed between the two.
 * [clock] is read under that lock too ([android.os.SystemClock.elapsedRealtime] on the phone),
 * so a call can't take a time from before a Stop and then look after it.
 */
internal class AgentStops(private val clock: () -> Long) {
    /** A Stop: when, the agents not yet told about it, and the count of Stops for that computer. */
    private class Stop(val at: Long, val untold: MutableSet<String>, val count: Long)

    private val lock = Any()
    private val stops = HashMap<String, Stop>()

    /**
     * A call by [agent] begins: the Stop count to pass to [endedByStop], or null
     * when the agent was stopped a moment ago and hasn't heard yet. It hears once;
     * the call after that goes ahead, starting a new session without asking.
     */
    fun begin(fingerprint: String, agent: String): Long? = synchronized(lock) {
        val stop = stops[fingerprint] ?: return@synchronized 0L
        if (AgentRules.stopNotice(stop.at, clock()) && stop.untold.remove(agent)) null else stop.count
    }

    /** Whether Stop was pressed since a call by [agent] began at Stop count [since]; [agent] is then told. */
    fun endedByStop(fingerprint: String, agent: String, since: Long): Boolean = synchronized(lock) {
        val stop = stops[fingerprint] ?: return@synchronized false
        if (!AgentRules.stoppedSince(since, stop.count)) return@synchronized false
        stop.untold.remove(agent)
        true
    }

    /** Stop pressed for [fingerprint]'s computer, ending [agents]' sessions. Agents an earlier Stop still owes a word keep it. */
    fun stop(fingerprint: String, agents: Set<String>) = synchronized(lock) {
        val now = clock()
        val last = stops[fingerprint]
        val owed = last?.takeIf { AgentRules.stopNotice(it.at, now) }?.untold.orEmpty()
        stops[fingerprint] = Stop(now, (agents + owed).toMutableSet(), (last?.count ?: 0L) + 1)
    }
}

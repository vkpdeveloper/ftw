package com.vkpdeveloper.ftw.link

/**
 * Background runs (Settings > Labs > Background runs): when the person tells their agent to do something in the
 * background, the agent asks for a hidden display of its own ([DevDisplay], kind hidden) and does its usual phone
 * work there, in any app but payment apps, while the person keeps using the phone. Pure, so it can be tested
 * without a phone.
 *
 * What it rests on, as Dev Mode's test display does: only the shell may open another app on a display CalmOS
 * makes, so apps go there through Dev Mode's debugging lane ([DevShell], Android 12+, full build). The display is
 * made so Android closes its apps' screens with it; a phone that won't do that gets no background runs, since its
 * apps would land on the person's screen when the run ends.
 */
internal object BackgroundRules {
    const val REQUEST = "agent.hidden"

    /** What agent.start's acts list says when this phone has background runs, for computers to offer them. */
    const val ACT = "hidden"

    /** Background runs open at once, all computers together. */
    const val MAX = DevDisplayRules.MAX

    /** The lane needs Android 12 (S). */
    const val MIN_SDK = 31

    const val OFF =
        "Background runs are off on the phone. The person can turn them on in CalmOS Settings > Labs > Background runs. Until then, work on the phone's screen (open_app without background)."
    const val NOT_THIS_BUILD =
        "This phone's CalmOS build has no background runs: they need the full build from GitHub, not the Google Play one. Work on the phone's screen instead."
    const val TOO_OLD = "Background runs need Android 12 or later on the phone. Work on the phone's screen instead."
    const val NEEDS_LANE =
        "Background runs need Dev Mode's debugging lane on the phone (Settings > Labs > Dev Mode > Debugging lane, paired once, on Wi-Fi), since Android lets only that open apps on a hidden display."
    const val GONE =
        "This agent's background run has ended (Stop on the phone, Background runs turned off, or no call for 15 minutes), so nothing was done. Open the app again with open_app and background true, or work on the phone's screen."
    const val NO_DESTROY =
        "This phone wouldn't make a hidden display that closes its apps when it goes, so a background run could leave apps on the person's screen. Background runs can't be used on this phone; work on the phone's screen instead."
    const val IN_DEV_RUN = "This agent's Dev Mode run already has a test display, and its calls act there. Finish it with dev_finish before a background run."
    const val HAS_BACKGROUND = "This agent has a background run open. End it (background with action end) before dev_start."
    const val NO_APP = "No app is open in this agent's background run yet."
    const val APP_ACTIONS =
        "App actions start on the phone's own screen, not a hidden display. Use intent, or tap through the app."

    /** Why a background run can't be had now; null when it can. [lane] is the lane's state word ([DevShell.state]). */
    fun refusal(full: Boolean, on: Boolean, sdk: Int, lane: String, laneWhy: String): String? = when {
        !full -> NOT_THIS_BUILD
        !on -> OFF
        sdk < MIN_SDK -> TOO_OLD
        lane != "connected" && lane != "paired" -> "$NEEDS_LANE Now: $laneWhy"
        else -> null
    }

    /**
     * Why [pkg] stays where it is: it is the app in front on the person's own screen ([phoneFront]), which a launch
     * on a hidden display would take away from them. Null when it may go.
     */
    fun inFront(pkg: String, label: String, phoneFront: String?): String? =
        if (pkg == phoneFront) {
            "$label is open on the person's screen now, so it isn't taken onto a hidden display while they use it. Wait until they leave it, ask them, or call open_app with background false to work on their screen."
        } else {
            null
        }

    /**
     * What an agent asking for a background run gets: its own display again ([own]), or a new one, closing idle ones
     * first; busy when all [MAX] are in use. [others] are every other run's, of either kind.
     */
    fun decide(own: DevDisplayRules.Slot?, others: List<DevDisplayRules.Slot>, idle: (DevDisplayRules.Slot) -> Boolean, nowMs: Long): DevDisplayRules.Decision {
        if (own != null) return DevDisplayRules.Decision.Reuse(own.id)
        val live = others.filterNot(idle)
        if (live.size >= MAX) {
            return DevDisplayRules.Decision.Busy(
                "All $MAX hidden displays are in use. Wait until one of these runs ends, or work on the phone's screen.\n" + DevDisplayRules.underWay(live, nowMs),
            )
        }
        return DevDisplayRules.Decision.Make(others.filter(idle).map { it.id })
    }

    /** Intent flags of a launcher's tap: new task, and bring an existing one forward as it is. */
    private const val LAUNCHER_FLAGS = "0x10200000"

    /**
     * `am start` for [component] on [display], as the launcher starts it, so an existing task of the app moves there
     * as it is rather than a second copy starting on top. [fresh] stops the app first.
     */
    fun launch(display: Int, component: String, fresh: Boolean): List<String> = buildList {
        addAll(listOf("am", "start", "--display", "$display", "-W"))
        if (fresh) add("-S")
        addAll(listOf("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-f", LAUNCHER_FLAGS, "-n", component))
    }

    /** An intent as `am start` takes it: the parts CalmOS's own intents use. */
    data class IntentParts(
        val action: String?,
        val data: String?,
        val type: String?,
        val categories: List<String>,
        val pkg: String?,
        val component: String?,
        val extras: Map<String, Any?>,
    )

    /**
     * `am start` for [parts] on [display], or null when an extra has a kind `am` can't pass (the intent then can't
     * go to a hidden display).
     */
    fun intent(display: Int, parts: IntentParts): List<String>? {
        val argv = mutableListOf("am", "start", "--display", "$display", "-W")
        parts.action?.let { argv += listOf("-a", it) }
        parts.data?.let { argv += listOf("-d", it) }
        parts.type?.let { argv += listOf("-t", it) }
        for (c in parts.categories) argv += listOf("-c", c)
        for ((key, value) in parts.extras.toSortedMap()) {
            argv += when (value) {
                null -> listOf("--esn", key)
                is String -> listOf("--es", key, value)
                is Boolean -> listOf("--ez", key, value.toString())
                is Int -> listOf("--ei", key, value.toString())
                is Long -> listOf("--el", key, value.toString())
                else -> return null
            }
        }
        when {
            parts.component != null -> argv += listOf("-n", parts.component)
            parts.pkg != null -> argv += listOf("-p", parts.pkg)
        }
        return argv
    }

    /**
     * Whether a hidden display's picture is all but black: what an app that blocks screenshots (FLAG_SECURE) draws
     * on a display CalmOS makes, though accessibility still reads its words. [pixels] are ARGB samples across it.
     */
    fun allDark(pixels: IntArray): Boolean = pixels.isNotEmpty() && pixels.all { p ->
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        r < 12 && g < 12 && b < 12
    }

    /**
     * A line of `am start`'s output that says it failed: an Error line, or an exception's own line, not the echoed
     * intent, whose component may have "Exception" in its name.
     */
    private val FAILURE = Regex("^(Error|Exception)|^[A-Za-z_$][\\w.$]*(Exception|Error)(:|$)")

    /** What `am start` printed when it failed, or null when it started (an existing task brought forward counts as started). */
    fun startFailure(out: String): String? {
        val line = out.lineSequence().map { it.trim() }.firstOrNull { FAILURE.containsMatchIn(it) }
        return line?.take(300)
    }
}

package com.vkpdeveloper.ftw.link

/**
 * Who gets a Dev Mode test display ([DevDisplay]): each agent's run has one of its own, up to [MAX]
 * at once, and one package is tested in one run at a time (two builds of an app with different
 * package names run side by side). A run that can't have one is told to wait, with every run under
 * way now (package, version, agent, display), so its agent can decide what to do.
 */
internal object DevDisplayRules {
    /** Test displays open at once with Multi test display on (one with it off). Each keeps its own frames and runs its own app, so more costs the phone memory. */
    const val MAX = 5

    /** How many may be open at once: [MAX] with Multi test display on, else the one. */
    fun max(multi: Boolean): Int = if (multi) MAX else 1

    /**
     * A test display a run has: its display, app (package, name and installed version, such as "1.4 (14)"),
     * the agent's name, whether it is the asking computer's, and since when.
     */
    /** A run's display; [leaving] is the app it still holds while it switches to [pkg], until that launch ends. */
    data class Slot(
        val id: Int,
        val pkg: String?,
        val label: String?,
        val agent: String,
        val mine: Boolean,
        val sinceMs: Long,
        val version: String? = null,
        val leaving: String? = null,
        /** A background run's hidden display ([BackgroundRules]), not a Dev Mode test run's. */
        val hidden: Boolean = false,
    )

    sealed class Decision {
        /** The asking agent's own display, used again. */
        data class Reuse(val id: Int) : Decision()
        /** A new display; [closeIdle] are idle displays closed first to make room. */
        data class Make(val closeIdle: List<Int>) : Decision()
        data class Busy(val message: String) : Decision()
    }

    /**
     * Whether keys sent now land on [target]: the phone has one keyboard, and it types into the field that has
     * focus on whichever display, so with test displays open that field must be on the run's own. Null [focusDisplay]
     * is a field Android doesn't place, let through.
     */
    fun keysLandOn(target: Int, focusDisplay: Int?): Boolean = focusDisplay == null || focusDisplay == target

    /**
     * Whether CalmOS keeps the phone's soft keyboard hidden now. Android shows the keyboard for a field on a test
     * display on the phone's own screen ([PHONE]), so while a field there has input focus it stays hidden; once a field
     * on the phone's screen has it, or no test display is open, it comes back. [focusDisplay] is the display of the
     * field with input focus, null when none or Android doesn't place it, which leaves [hidden], how it is now.
     */
    fun keyboardHidden(open: Boolean, focusDisplay: Int?, hidden: Boolean): Boolean = when {
        !open -> false
        focusDisplay == null -> hidden
        else -> focusDisplay != PHONE
    }

    /**
     * Whether a run's request on its test display may hide the keyboard ahead of a tap that would focus a field
     * there: not while a field on the phone's own screen has input focus, which the person may be typing in.
     */
    fun hideAhead(focusDisplay: Int?): Boolean = focusDisplay != PHONE

    /** The phone's own screen, Android's default display. */
    private const val PHONE = 0

    /** How a new screen on the phone's own display came from a run on a test display ([phoneScreen]). */
    enum class PhoneLeak {
        /** The app under test opened it: a window it started in a new task, which Android puts on the phone's screen. */
        SELF,
        /** Another app opened just after a step there: most likely one the app under test started (a sign-in, the browser, a share). */
        LIKELY,
    }

    /**
     * Whether [pkg] coming to the front of the phone's own screen came from a run testing [watched] on a test
     * display: null when it was already in front there ([previous]), is the person's home screen, the keyboard
     * or the system ([ignored]), or opened with no step of the run just before ([steppedLately]).
     */
    fun phoneScreen(pkg: String, previous: String?, watched: String, steppedLately: Boolean, ignored: Set<String>): PhoneLeak? = when {
        pkg == previous || pkg in ignored -> null
        pkg == watched -> PhoneLeak.SELF
        steppedLately -> PhoneLeak.LIKELY
        else -> null
    }

    /** Why [pkg] can't be opened: another live run is testing it, with every run under way; null when it can. */
    fun taken(pkg: String, others: List<Slot>, idle: (Slot) -> Boolean, nowMs: Long): String? {
        val live = others.filterNot(idle)
        val same = live.firstOrNull { it.pkg == pkg }
            ?: live.firstOrNull { it.leaving == pkg }?.copy(pkg = pkg, label = null, version = null)
            ?: return null
        return sameApp(same) + "\n" + underWay(live, nowMs)
    }

    /**
     * What an agent asking for a test display for [pkg] gets. [own] is its display if it has one;
     * [others] are every other run's, each with whether it is [idle] (no call for a while).
     */
    fun decide(pkg: String, own: Slot?, others: List<Slot>, idle: (Slot) -> Boolean, nowMs: Long, max: Int = MAX): Decision {
        taken(pkg, others, idle, nowMs)?.let { return Decision.Busy(it) }
        val live = others.filterNot(idle)
        if (own != null) return Decision.Reuse(own.id)
        if (live.size >= max) return Decision.Busy(full(max) + "\n" + underWay(live, nowMs))
        return Decision.Make(others.filter(idle).map { it.id })
    }

    private fun sameApp(same: Slot): String = if (same.hidden) {
        "${name(same)} is open in ${who(same)}'s background run on hidden display ${same.id}, and one app runs on one display at a time: wait until that run ends, then try again."
    } else {
        "${name(same)} is already being tested by ${who(same)} on test display ${same.id}. One package is tested in one run at a time (a build with another package name can run beside it): wait until that run finishes, then call dev_start again."
    }

    private fun full(max: Int): String = if (max <= 1) {
        "Another run is using the test display. Wait until it finishes, then call dev_start again (display \"phone\" would test on the person's own screen, which they may be using). With Settings > Labs > Dev Mode > Multi test display on, each run gets one of its own."
    } else {
        "All $max test displays are in use. Wait until one of these runs finishes, then call dev_start again (display \"phone\" would test on the person's own screen, which they may be using)."
    }

    /** The runs under way, a line each. */
    fun underWay(slots: List<Slot>, nowMs: Long): String =
        "Under way now:\n" + slots.sortedBy { it.id }.joinToString("\n") { "- ${name(it)}: ${who(it)}, ${if (it.hidden) "hidden display" else "test display"} ${it.id}, ${minutes(nowMs - it.sinceMs)}" }

    /** "Todo (com.example.todo) 1.4 (14)": its name, package and installed version. */
    private fun name(slot: Slot): String {
        val pkg = slot.pkg
        if (pkg.isNullOrBlank()) return "No app yet"
        val app = if (slot.label.isNullOrBlank() || slot.label == pkg) pkg else "${slot.label} ($pkg)"
        return if (slot.version.isNullOrBlank()) app else "$app ${slot.version}"
    }

    /** A version as runs show it: "1.4 (14)", or the code alone. */
    fun version(name: String?, code: Long?): String? = when {
        code == null -> name?.takeIf { it.isNotBlank() }
        name.isNullOrBlank() -> "($code)"
        else -> "$name ($code)"
    }

    private fun who(slot: Slot): String = slot.agent.ifBlank { "an agent" } + if (slot.mine) "" else " on another computer"

    private fun minutes(ms: Long): String {
        val m = (ms.coerceAtLeast(0) / 60_000).toInt()
        return if (m < 1) "started under a minute ago" else "started $m min ago"
    }
}

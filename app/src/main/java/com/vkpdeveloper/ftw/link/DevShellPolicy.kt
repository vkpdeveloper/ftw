package com.vkpdeveloper.ftw.link

/**
 * Which shell commands an agent may run on the phone in Dev Mode, through the
 * phone's own debugging lane ([DevShell]). The same rules as the computer's
 * devpolicy.ts, which checks commands for a cable; the phone checks them again
 * here, so a computer can't run more than these. Commands that act on an app
 * must name one of Dev Mode's test apps, never the person's own apps.
 */
object DevShellPolicy {
    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    /** Settings an agent may change for a test: animations and text size. */
    val SETTINGS_PUT = setOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale", "font_scale")

    /** dumpsys services worth reading for a test; others (notifications, accounts) hold the person's own things. */
    val DUMPSYS = setOf("activity", "package", "meminfo", "gfxinfo", "window", "display", "cpuinfo", "batterystats", "procstats", "jobscheduler", "alarm", "battery", "input")

    private val RUN_AS = setOf("ls", "cat", "find", "du", "stat")
    private val LOGCAT_FLAGS = Regex("^(-d|-b|-v|-t|-T|-e|--pid|-s|crash|main|system|events|all|brief|threadtime|time|long|\\*:[VDIWEFS]|[A-Za-z0-9_.$-]+:[VDIWEFS]|\\d+|--uid)$")
    private val INPUT = setOf("tap", "swipe", "text", "keyevent", "draganddrop", "roll", "press")
    private val NUMBER = Regex("^\\d+(\\.\\d+)?$")

    /** Null when [argv] may run, else why not. */
    fun check(argv: List<String>, tests: Set<String>): String? {
        if (argv.isEmpty() || argv.any { it.length > 2000 || it.contains('\u0000') }) return "Give the command as a list of words."
        val isTest = { arg: String? -> arg != null && packageOf(arg) in tests }
        val notTest = { arg: String? -> "${arg ?: "That app"} isn't one of Dev Mode's test apps. Install it with dev_install first, or ask the person to add it in Settings > Labs > Dev Mode." }
        val cmd = argv[0]
        val rest = argv.drop(1)
        return when (cmd) {
            "getprop" -> null
            "pidof" -> if (rest.size == 1 && isTest(rest[0])) null else notTest(rest.firstOrNull())
            "pm" -> checkPm(rest, isTest, notTest)
            "am" -> checkAm(rest, isTest, notTest)
            "cmd" -> {
                val service = rest.getOrNull(0)
                val args = rest.drop(1)
                when {
                    service == "package" -> checkPm(args, isTest, notTest)
                    service == "activity" -> checkAm(args, isTest, notTest)
                    service == "uimode" && args.getOrNull(0) == "night" && (args.size == 1 || args.getOrNull(1) in setOf("yes", "no", "auto")) -> null
                    service == "appops" && args.getOrNull(0) in setOf("get", "set", "reset") -> if (isTest(args.getOrNull(1))) null else notTest(args.getOrNull(1))
                    else -> "cmd ${service.orEmpty()} isn't allowed. Use cmd package, cmd activity, cmd appops or cmd uimode night."
                }
            }
            "dumpsys" -> {
                val service = rest.getOrNull(0)
                if (service == null || service !in DUMPSYS) "dumpsys ${service.orEmpty()} isn't allowed. These are: ${DUMPSYS.joinToString(", ")}." else null
            }
            "settings" -> {
                val verb = rest.getOrNull(0)
                val table = rest.getOrNull(1)
                val key = rest.getOrNull(2)
                when {
                    table !in setOf("global", "system", "secure") -> "settings needs global, system or secure."
                    verb == "get" && key != null && rest.size == 3 -> null
                    verb == "put" && key != null && key in SETTINGS_PUT && rest.size == 4 && NUMBER.matches(rest[3]) -> null
                    else -> "Only settings get, and settings put for ${SETTINGS_PUT.joinToString(", ")}, are allowed."
                }
            }
            "input" -> if (rest.getOrNull(0) in INPUT) null else "input tap, swipe, text, keyevent, press, roll or draganddrop."
            "wm" -> if (rest.size == 1 && rest[0] in setOf("size", "density")) null else "Only wm size and wm density, to read them."
            "logcat" -> when {
                "-d" !in rest -> "logcat needs -d, so it prints what is there and stops."
                rest.all { LOGCAT_FLAGS.matches(it) } -> null
                else -> "That logcat option isn't allowed."
            }
            "run-as" -> when {
                !isTest(rest.getOrNull(0)) -> notTest(rest.getOrNull(0))
                rest.getOrNull(1) in RUN_AS -> null
                else -> "run-as can run ${RUN_AS.joinToString(", ")}."
            }
            "monkey" -> {
                val at = rest.indexOf("-p")
                if (at >= 0 && isTest(rest.getOrNull(at + 1))) null else notTest(if (at >= 0) rest.getOrNull(at + 1) else null)
            }
            else -> "$cmd isn't allowed. These are: pm, am, cmd, dumpsys, settings, input, wm, logcat, getprop, pidof, run-as, monkey."
        }
    }

    private fun checkPm(args: List<String>, isTest: (String?) -> Boolean, notTest: (String?) -> String): String? {
        val verb = args.getOrNull(0)
        val last = args.drop(1).firstOrNull { !it.startsWith("-") }
        return when (verb) {
            "list", "path", "dump" -> null
            "clear", "uninstall", "enable", "disable-user", "suspend", "unsuspend", "grant", "revoke" -> if (isTest(last)) null else notTest(last)
            "reset-permissions" -> "reset-permissions resets every app; use pm revoke."
            else -> "pm ${verb.orEmpty()} isn't allowed. Use list, path, dump, clear, uninstall, grant, revoke, enable, disable-user, suspend or unsuspend."
        }
    }

    private fun checkAm(args: List<String>, isTest: (String?) -> Boolean, notTest: (String?) -> String): String? {
        val verb = args.getOrNull(0)
        val rest = args.drop(1)
        return when (verb) {
            "force-stop", "kill", "set-inactive", "clear-debug-app" -> if (isTest(rest.firstOrNull { !it.startsWith("-") })) null else notTest(rest.lastOrNull())
            "set-debug-app", "instrument" -> if (isTest(rest.lastOrNull())) null else notTest(rest.lastOrNull())
            "start", "start-activity", "startservice", "start-service", "start-foreground-service", "broadcast" -> {
                val n = rest.indexOf("-n")
                val p = rest.indexOf("-p")
                val target = if (n >= 0) rest.getOrNull(n + 1) else if (p >= 0) rest.getOrNull(p + 1) else null
                when {
                    target == null -> "am $verb needs -n package/activity or -p package, naming a test app."
                    isTest(target) -> null
                    else -> notTest(target)
                }
            }
            "stack", "get-current-user" -> null
            else -> "am ${verb.orEmpty()} isn't allowed. Use start, force-stop, kill, broadcast, instrument or set-debug-app."
        }
    }

    /** The package of "pkg" or "pkg/.Activity". */
    fun packageOf(arg: String): String = arg.substringBefore('/')

    fun isPackage(name: String): Boolean = PACKAGE.matches(name)

    /** One shell line from [argv], each word in single quotes so nothing in it is read by the shell. */
    fun shellLine(argv: List<String>): String = argv.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }
}

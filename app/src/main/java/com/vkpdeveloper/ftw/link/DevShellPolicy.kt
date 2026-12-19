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

    /** Test switches that are on or off (0 or 1), each in its own table: show taps, pointer location, don't keep activities. */
    val SETTINGS_SWITCHES = mapOf("show_touches" to "system", "pointer_location" to "system", "always_finish_activities" to "global")

    /** Display size a test switch may set, in dpi. */
    val DENSITY = 72..1000

    /** A list of BCP-47 language tags, such as "hi" or "en-US,fr". */
    private val LOCALES = Regex("^[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8})*(,[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8})*)*$")

    /** dumpsys services worth reading for a test; others (notifications, accounts) hold the person's own things. */
    val DUMPSYS = setOf("activity", "package", "meminfo", "gfxinfo", "window", "display", "cpuinfo", "batterystats", "procstats", "jobscheduler", "alarm", "battery", "input")

    private val RUN_AS = setOf("ls", "cat", "du", "stat")
    private val LOGCAT_FLAGS = Regex("^(-d|-b|-v|-t|-T|-e|--pid|-s|crash|main|system|events|all|brief|threadtime|time|long|\\*:[VDIWEFS]|[A-Za-z0-9_.$-]+:[VDIWEFS]|\\d+|--uid)$")
    /** dumpsys arguments that change state rather than read it. */
    private val DUMPSYS_ACTIONS = setOf("set", "unplug", "reset", "--reset", "enable", "disable", "--enable", "--disable", "--write", "write", "run", "clear", "--clear", "suspend", "--settle")
    private val NUMBER = Regex("^\\d+(\\.\\d+)?$")

    /** The app an uninstall command ([argv], already allowed) removes, or null when it isn't one. */
    fun uninstalled(argv: List<String>): String? {
        val pm = when {
            argv.getOrNull(0) == "pm" -> argv.drop(1)
            argv.getOrNull(0) == "cmd" && argv.getOrNull(1) == "package" -> argv.drop(2)
            else -> return null
        }
        if (pm.getOrNull(0) != "uninstall") return null
        return pm.drop(1).lastOrNull { !it.startsWith("-") && isPackage(it) }
    }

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
                    service == "locale" && args.getOrNull(0) == "set-app-locales" -> checkLocales(args.drop(1), isTest, notTest)
                    else -> "cmd ${service.orEmpty()} isn't allowed. Use cmd package, cmd activity, cmd appops, cmd uimode night or cmd locale set-app-locales."
                }
            }
            "dumpsys" -> {
                val service = rest.getOrNull(0)
                val action = rest.drop(1).firstOrNull { it in DUMPSYS_ACTIONS }
                when {
                    service == null || service !in DUMPSYS -> "dumpsys ${service.orEmpty()} isn't allowed. These are: ${DUMPSYS.joinToString(", ")}."
                    // Read only: battery's set/unplug/reset and batterystats --reset change the phone, not a test app.
                    service == "battery" && rest.size > 1 -> "dumpsys battery reads the battery; it takes nothing more."
                    action != null -> "dumpsys $service $action changes the phone; only reading is allowed."
                    else -> null
                }
            }
            "settings" -> {
                val verb = rest.getOrNull(0)
                val table = rest.getOrNull(1)
                val key = rest.getOrNull(2)
                when {
                    table !in setOf("global", "system", "secure") -> "settings needs global, system or secure."
                    verb == "get" && key != null && rest.size == 3 -> null
                    verb == "put" && key != null && key in SETTINGS_PUT && rest.size == 4 && NUMBER.matches(rest[3]) -> null
                    verb == "put" && key != null && SETTINGS_SWITCHES[key] == table && rest.size == 4 && rest[3] in setOf("0", "1") -> null
                    else -> "Only settings get, settings put for ${SETTINGS_PUT.joinToString(", ")}, and 0 or 1 for ${SETTINGS_SWITCHES.entries.joinToString(", ") { "${it.value} ${it.key}" }}, are allowed."
                }
            }
            "wm" -> when {
                rest.size == 1 && rest[0] in setOf("size", "density") -> null
                rest.size == 2 && rest[0] == "density" && (rest[1] == "reset" || (rest[1].isNotEmpty() && rest[1].all { it in '0'..'9' } && rest[1].length <= 4 && rest[1].toInt() in DENSITY)) -> null
                else -> "Only wm size and wm density to read them, and wm density ${DENSITY.first} to ${DENSITY.last} or reset."
            }
            "setprop" -> if (rest.size == 2 && rest[0] == "debug.layout" && rest[1] in setOf("true", "false")) null else "Only setprop debug.layout true or false is allowed."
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
                val targets = rest.indices.filter { rest[it] == "-p" }.map { rest.getOrNull(it + 1) }
                when {
                    rest.any { it in MONKEY_FILES } -> "monkey's package list files, script files and --port aren't allowed; name test apps with -p."
                    targets.isEmpty() -> notTest(null)
                    else -> targets.indexOfFirst { !isTest(it) }.takeIf { it >= 0 }?.let { notTest(targets[it]) }
                }
            }
            else -> "$cmd isn't allowed. These are: pm, am, cmd, dumpsys, settings, wm, logcat, getprop, setprop, pidof, run-as, monkey. To tap, type or press keys, use the agent's own tools, which leave protected screens to the person."
        }
    }

    /** monkey options that read packages or input from a file or a port, past the -p check. */
    private val MONKEY_FILES = setOf("--pkg-whitelist-file", "--pkg-blacklist-file", "--pkg-allowlist-file", "--pkg-blocklist-file", "-f", "--port")

    /** Options of am's intent commands, by how many values each takes. Anything else, including a trailing intent URI, is refused. */
    private val INTENT_FLAGS = Options(
        none = setOf("-W", "-S", "-D", "--activity-clear-task", "--activity-new-task", "--activity-clear-top", "--activity-single-top", "--activity-no-history", "--activity-reorder-to-front", "--receiver-foreground", "--include-stopped-packages"),
        one = setOf("-n", "-p", "-a", "-d", "-t", "-c", "-f", "--user", "--esn", "--display"),
        two = setOf("-e", "--es", "--ei", "--ez", "--el", "--ef", "--eu", "--ecn"),
    )
    private val USER = Options(one = setOf("--user"))

    internal class Options(val none: Set<String> = emptySet(), val one: Set<String> = emptySet(), val two: Set<String> = emptySet())

    /** An argument list split into its options (with values) and its other words; null when it has an option [options] doesn't know. */
    internal class Parsed(val values: List<Pair<String, String>>, val words: List<String>)

    internal fun parse(args: List<String>, options: Options): Parsed? {
        val values = mutableListOf<Pair<String, String>>()
        val words = mutableListOf<String>()
        var i = 0
        while (i < args.size) {
            val arg = args[i]
            when {
                arg in options.none -> i += 1
                arg in options.one -> { values += arg to (args.getOrNull(i + 1) ?: return null); i += 2 }
                arg in options.two -> { if (i + 2 >= args.size) return null; values += arg to args[i + 1]; i += 3 }
                arg.startsWith("-") -> return null
                else -> { words += arg; i += 1 }
            }
        }
        return Parsed(values, words)
    }

    /** One app, and optionally words that aren't apps ([extra] says which), after the options. */
    private fun oneApp(args: List<String>, options: Options, isTest: (String?) -> Boolean, notTest: (String?) -> String, extra: (List<String>) -> Boolean = { it.isEmpty() }): String? {
        val parsed = parse(args, options) ?: return "That option isn't allowed here."
        val app = parsed.words.firstOrNull()
        return when {
            !isTest(app) -> notTest(app)
            !extra(parsed.words.drop(1)) -> "Name one test app, and nothing else."
            else -> null
        }
    }

    /** cmd locale set-app-locales: one test app, optionally --user and --locales (none puts back the phone's language). */
    private fun checkLocales(args: List<String>, isTest: (String?) -> Boolean, notTest: (String?) -> String): String? {
        val app = args.getOrNull(0)
        if (!isTest(app)) return notTest(app)
        val parsed = parse(args.drop(1), Options(one = setOf("--user", "--locales"))) ?: return "cmd locale set-app-locales takes --user and --locales only."
        val names = parsed.values.map { it.first }
        return when {
            parsed.words.isNotEmpty() -> "Name one test app, and nothing else."
            names.size != names.toSet().size -> "Give --user and --locales once each."
            parsed.values.any { it.first == "--user" && !(it.second.isNotEmpty() && it.second.length <= 6 && it.second.all { c -> c in '0'..'9' }) } -> "--user takes a number."
            parsed.values.any { it.first == "--locales" && !LOCALES.matches(it.second) } -> "--locales takes language tags, such as hi or en-US,fr."
            else -> null
        }
    }

    private fun checkPm(args: List<String>, isTest: (String?) -> Boolean, notTest: (String?) -> String): String? {
        val verb = args.getOrNull(0)
        val rest = args.drop(1)
        return when (verb) {
            "list", "path", "dump" -> null
            "clear", "uninstall", "enable", "disable-user", "suspend", "unsuspend" -> oneApp(rest, Options(none = setOf("-k"), one = setOf("--user")), isTest, notTest)
            "grant", "revoke" -> oneApp(rest, USER, isTest, notTest) { it.size == 1 }
            "reset-permissions" -> "reset-permissions resets every app; use pm revoke."
            else -> "pm ${verb.orEmpty()} isn't allowed. Use list, path, dump, clear, uninstall, grant, revoke, enable, disable-user, suspend or unsuspend."
        }
    }

    private fun checkAm(args: List<String>, isTest: (String?) -> Boolean, notTest: (String?) -> String): String? {
        val verb = args.getOrNull(0)
        val rest = args.drop(1)
        return when (verb) {
            "force-stop", "kill", "clear-debug-app" -> oneApp(rest, USER, isTest, notTest)
            "set-inactive" -> oneApp(rest, USER, isTest, notTest) { it.isEmpty() || (it.size == 1 && it[0] in setOf("true", "false")) }
            "set-debug-app" -> oneApp(rest, Options(none = setOf("-w", "--persistent")), isTest, notTest)
            "instrument" -> oneApp(rest, Options(none = setOf("-r", "-w", "--no-window-animation", "--no-hidden-api-checks", "--no-isolated-storage"), one = setOf("--user"), two = setOf("-e")), isTest, notTest)
            "start", "start-activity", "startservice", "start-service", "start-foreground-service", "broadcast" -> {
                val parsed = parse(rest, INTENT_FLAGS) ?: return "That am option isn't allowed. Use -n, -p, -a, -d, -t, -c, -f, the extras (-e, --es, --ei, --ez, --el, --ef, --eu), --display, -W and -S."
                val targets = parsed.values.filter { it.first == "-n" || it.first == "-p" }.map { it.second }
                when {
                    parsed.words.isNotEmpty() -> "am $verb takes no intent URI; use -n, -p, -a and -d."
                    targets.isEmpty() -> "am $verb needs -n package/activity or -p package, naming a test app."
                    else -> targets.firstOrNull { !isTest(it) }?.let { notTest(it) }
                }
            }
            // list and info read; move-task and remove act on the person's own tasks.
            "stack" -> if (rest.getOrNull(0) in setOf("list", "info")) null else "am stack list and am stack info are the only stack commands allowed."
            "get-current-user" -> null
            else -> "am ${verb.orEmpty()} isn't allowed. Use start, force-stop, kill, broadcast, instrument or set-debug-app."
        }
    }

    /** The package of "pkg" or "pkg/.Activity". */
    fun packageOf(arg: String): String = arg.substringBefore('/')

    fun isPackage(name: String): Boolean = PACKAGE.matches(name)

    /** One shell line from [argv], each word in single quotes so nothing in it is read by the shell. */
    fun shellLine(argv: List<String>): String = argv.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }
}

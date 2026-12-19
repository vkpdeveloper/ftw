package com.vkpdeveloper.ftw.link

import java.math.BigDecimal

/**
 * Dev Mode's test switches ([DevSwitches]) as plain rules, apart from Android
 * so they're tested on the JVM: which settings there are, the values each
 * takes, the shell commands that read and set them, how what CalmOS changed
 * is kept, and what Restore does with it.
 *
 * Every value is kept as text in one form, so what CalmOS set can be told
 * apart from what the person set by hand since: "yes", "no" or "auto" for
 * dark mode; a scale such as "1.3" for text size; "reset" or a dpi for
 * display size; language tags ("" for the phone's own) for an app's
 * language; three scales "w,t,a" for animations; "1" or "0" for the on or
 * off ones; "true" or "false" for layout bounds.
 */
object DevSwitchRules {
    const val DARK = "dark"
    const val FONT_SCALE = "font_scale"
    const val DENSITY = "density"
    const val APP_LOCALE = "app_locale"
    const val ANIMATIONS = "animations"
    const val SHOW_TAPS = "show_taps"
    const val POINTER_LOCATION = "pointer_location"
    const val DONT_KEEP_ACTIVITIES = "dont_keep_activities"
    const val LAYOUT_BOUNDS = "layout_bounds"

    /** Every switch, in the order the card lists them and changes are put back in reverse. */
    val SETTINGS = listOf(DARK, FONT_SCALE, DENSITY, APP_LOCALE, ANIMATIONS, SHOW_TAPS, POINTER_LOCATION, DONT_KEEP_ACTIVITIES, LAYOUT_BOUNDS)

    /** Text sizes; past 1.3 only on Android 14 and later. */
    val FONT_SCALES = listOf("0.85", "1", "1.15", "1.3", "1.5", "2")
    private const val BIG_TEXT_SDK = 34

    /** Display sizes by name, as a share of the phone's own density; Default puts it back. */
    val DENSITY_NAMES = linkedMapOf("smaller" to 0.85, "default" to 1.0, "larger" to 1.15, "largest" to 1.3)

    val ANIMATION_SCALES = listOf("0", "0.5", "1", "2", "5")
    private val ANIMATION_KEYS = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")

    /** The on-or-off switches' settings, by table and name. */
    private val TOGGLES = mapOf(
        SHOW_TAPS to ("system" to "show_touches"),
        POINTER_LOCATION to ("system" to "pointer_location"),
        DONT_KEEP_ACTIVITIES to ("global" to "always_finish_activities"),
    )

    /** Per-app language needs Android 13. */
    const val APP_LOCALE_SDK = 33

    private val LOCALES = Regex("^[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8})*(,[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8})*)*$")
    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    /** One switch CalmOS changed: what it was before, and what CalmOS set. */
    data class Entry(val key: String, val before: String, val now: String) {
        val setting: String get() = settingOf(key)
        val pkg: String? get() = pkgOf(key)
    }

    /** The key a switch is kept under: the setting, or for an app's language the setting and its app. */
    fun key(setting: String, pkg: String?): String = if (setting == APP_LOCALE) "$APP_LOCALE:$pkg" else setting

    fun settingOf(key: String): String = key.substringBefore(':')

    fun pkgOf(key: String): String? = key.substringAfter(':', "").ifEmpty { null }

    /** The kept list as text, one switch a line, in the order they were first changed. */
    fun encode(entries: List<Entry>): String = entries.joinToString("\n") { "${it.key}\t${it.before}\t${it.now}" }

    /** The kept list from [encode]; a line it doesn't know is dropped. */
    fun decode(text: String?): List<Entry> {
        if (text.isNullOrBlank()) return emptyList()
        val seen = mutableSetOf<String>()
        return text.split('\n').mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size != 3) return@mapNotNull null
            val (key, before, now) = parts
            val setting = settingOf(key)
            when {
                setting !in SETTINGS -> null
                setting == APP_LOCALE && pkgOf(key)?.let { PACKAGE.matches(it) } != true -> null
                setting != APP_LOCALE && key != setting -> null
                !seen.add(key) -> null
                else -> Entry(key, before, now)
            }
        }
    }

    /**
     * The list after CalmOS set [key] from [before] (read just now, or kept from the first change) to [now]: a
     * new switch goes at the end, a known one keeps its place and its first "before", and one set back to its
     * "before" leaves the list.
     */
    fun record(entries: List<Entry>, key: String, before: String, now: String): List<Entry> {
        val old = entries.firstOrNull { it.key == key }
        val first = old?.before ?: before
        if (same(settingOf(key), first, now)) return entries.filter { it.key != key }
        return if (old != null) entries.map { if (it.key == key) it.copy(now = now) else it } else entries + Entry(key, first, now)
    }

    /** Whether two values of [setting] are the same, so 1.30 and 1.3 are. */
    fun same(setting: String, a: String, b: String): Boolean = when (setting) {
        FONT_SCALE -> number(a) == number(b)
        ANIMATIONS -> a.split(',').map(::number) == b.split(',').map(::number)
        APP_LOCALE -> a.split(',').filter { it.isNotBlank() }.map { it.lowercase() } == b.split(',').filter { it.isNotBlank() }.map { it.lowercase() }
        else -> a == b
    }

    /** A scale as text, without trailing zeros: "1.30" is "1.3", "1.0" is "1". Null when it isn't a number. */
    fun number(text: String): String? = text.trim().toBigDecimalOrNull()?.stripTrailingZeros()?.let {
        if (it.signum() == 0) "0" else it.toPlainString()
    }

    /** The scales the phone takes as text size. */
    fun fontScales(sdk: Int): List<String> = FONT_SCALES.filter { sdk >= BIG_TEXT_SDK || (it.toBigDecimal() <= BigDecimal("1.3")) }

    /** The dpi a named display size comes to on a phone whose own density is [physical]. */
    fun densityFor(name: String, physical: Int): String? {
        val share = DENSITY_NAMES[name] ?: return null
        if (name == "default" || physical <= 0) return if (name == "default") "reset" else null
        return Math.round(physical * share).toInt().coerceIn(DevShellPolicy.DENSITY.first, DevShellPolicy.DENSITY.last).toString()
    }

    /** A display size's name when [dpi] is one of them on this phone, else null. */
    fun densityName(dpi: String, physical: Int): String? {
        if (dpi == "reset") return "default"
        return DENSITY_NAMES.keys.firstOrNull { it != "default" && densityFor(it, physical) == dpi }
    }

    /**
     * The value to set [setting] to for an agent's or the card's [value], in the form the list keeps; throws with a
     * line for the agent when it can't be. [physical] is the phone's own density, for the named display sizes.
     */
    fun target(setting: String, value: String, sdk: Int, physical: Int): String {
        val v = value.trim().lowercase()
        return when (setting) {
            DARK -> when (v) {
                "dark", "yes", "on", "true" -> "yes"
                "light", "no", "off", "false" -> "no"
                "system", "auto" -> "auto"
                else -> fail("Dark mode takes dark, light or system.")
            }
            FONT_SCALE -> {
                val n = number(v.removeSuffix("x").removeSuffix("×")) ?: fail("Text size takes a scale: ${fontScales(sdk).joinToString(", ")}.")
                when {
                    n in fontScales(sdk) -> n
                    n in FONT_SCALES -> fail("This phone takes text sizes up to 1.3 (larger needs Android 14).")
                    else -> fail("Text size takes ${fontScales(sdk).joinToString(", ")}.")
                }
            }
            DENSITY -> when {
                v == "reset" -> "reset"
                v in DENSITY_NAMES -> densityFor(v, physical) ?: fail("This phone didn't say its own display size, so give a dpi instead.")
                v.isNotEmpty() && v.length <= 4 && v.all { it in '0'..'9' } && v.toInt() in DevShellPolicy.DENSITY -> v.toInt().toString()
                else -> fail("Display size takes smaller, default, larger, largest, or a dpi from ${DevShellPolicy.DENSITY.first} to ${DevShellPolicy.DENSITY.last}.")
            }
            APP_LOCALE -> {
                if (sdk < APP_LOCALE_SDK) fail("This phone doesn't allow per-app language (Android $sdk; it needs Android 13).")
                when {
                    v.isEmpty() || v == "system" || v == "default" || v == "reset" -> ""
                    // The same language twice is one to Android, so it's kept once, in the order given.
                    LOCALES.matches(value.trim()) -> value.trim().split(',').distinctBy { it.lowercase() }.joinToString(",")
                    else -> fail("App language takes language tags, such as hi, ar or en-US, or system.")
                }
            }
            ANIMATIONS -> {
                val n = if (v == "off") "0" else number(v.removeSuffix("x").removeSuffix("×"))
                if (n !in ANIMATION_SCALES) fail("Animations take off, 0.5, 1, 2 or 5.")
                listOf(n, n, n).joinToString(",")
            }
            SHOW_TAPS, POINTER_LOCATION, DONT_KEEP_ACTIVITIES -> when (v) {
                "on", "true", "1", "yes" -> "1"
                "off", "false", "0", "no" -> "0"
                else -> fail("This switch takes on or off.")
            }
            LAYOUT_BOUNDS -> when (v) {
                "on", "true", "1", "yes" -> "true"
                "off", "false", "0", "no" -> "false"
                else -> fail("Layout bounds take on or off.")
            }
            else -> fail("There is no test switch called $setting. These are: ${SETTINGS.joinToString(", ")}.")
        }
    }

    private fun fail(why: String): Nothing = throw IllegalArgumentException(why)

    /** For an on/off switch read as [current] ("1" or "true" when on): the value that turns it the other way. */
    fun flipped(current: String): String = if (current.trim() == "1" || current.trim() == "true") "off" else "on"

    /** The shell commands that read [setting]; app language is read by Android itself, so it has none. */
    fun reads(setting: String): List<List<String>> = when (setting) {
        DARK -> listOf(listOf("cmd", "uimode", "night"))
        FONT_SCALE -> listOf(listOf("settings", "get", "system", "font_scale"))
        DENSITY -> listOf(listOf("wm", "density"))
        ANIMATIONS -> ANIMATION_KEYS.map { listOf("settings", "get", "global", it) }
        SHOW_TAPS, POINTER_LOCATION, DONT_KEEP_ACTIVITIES -> TOGGLES.getValue(setting).let { (table, name) -> listOf(listOf("settings", "get", table, name)) }
        LAYOUT_BOUNDS -> listOf(listOf("getprop", "debug.layout"))
        else -> emptyList()
    }

    /** [setting]'s value from what its [reads] printed, one output each; null when it can't be told. */
    fun parse(setting: String, outputs: List<String>): String? {
        val out = outputs.map { it.trim() }
        fun scale(text: String?): String? = if (text == null || text.isEmpty() || text == "null") "1" else number(text)
        return when (setting) {
            // "Night mode: yes"; custom schedules ("custom", "custom_schedule", "custom_bedtime") are kept as they read.
            DARK -> out.firstOrNull()?.substringAfter(':')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && ' ' !in it }
            FONT_SCALE -> scale(out.firstOrNull())
            DENSITY -> {
                val text = out.firstOrNull() ?: return null
                val override = Regex("Override density:\\s*(\\d+)").find(text)?.groupValues?.get(1)
                when {
                    override != null -> override.toInt().toString()
                    Regex("Physical density:\\s*\\d+").containsMatchIn(text) -> "reset"
                    else -> null
                }
            }
            ANIMATIONS -> if (out.size != 3) null else out.map(::scale).takeIf { all -> all.none { it == null } }?.joinToString(",")
            SHOW_TAPS, POINTER_LOCATION, DONT_KEEP_ACTIVITIES -> when (out.firstOrNull()) {
                null -> null
                "", "null", "0" -> "0"
                "1" -> "1"
                else -> null
            }
            LAYOUT_BOUNDS -> if (out.firstOrNull() == "true") "true" else "false"
            else -> null
        }
    }

    /** The commands that set [key] to [value]. */
    fun sets(key: String, value: String): List<List<String>> = when (settingOf(key)) {
        DARK -> listOf(listOf("cmd", "uimode", "night", value))
        FONT_SCALE -> listOf(listOf("settings", "put", "system", "font_scale", value))
        DENSITY -> listOf(listOf("wm", "density", value))
        APP_LOCALE -> {
            val pkg = pkgOf(key).orEmpty()
            if (value.isEmpty()) listOf(listOf("cmd", "locale", "set-app-locales", pkg)) else listOf(listOf("cmd", "locale", "set-app-locales", pkg, "--locales", value))
        }
        ANIMATIONS -> {
            val parts = value.split(',')
            ANIMATION_KEYS.mapIndexed { i, name -> listOf("settings", "put", "global", name, parts.getOrElse(i) { parts.first() }) }
        }
        SHOW_TAPS, POINTER_LOCATION, DONT_KEEP_ACTIVITIES -> TOGGLES.getValue(settingOf(key)).let { (table, name) -> listOf(listOf("settings", "put", table, name, value)) }
        LAYOUT_BOUNDS -> listOf(listOf("setprop", "debug.layout", value))
        else -> emptyList()
    }

    /**
     * Whether an agent's own shell command ([DevShellPolicy] allows it) is one of the switches that came with test
     * switches: display size, show taps, pointer location, don't keep activities, an app's language, layout bounds.
     * dev.shell sends those to dev_switch, so each is kept and put back like the rest.
     */
    fun isSwitchCommand(argv: List<String>): Boolean = when (argv.getOrNull(0)) {
        "wm" -> argv.getOrNull(1) == "density" && argv.size > 2
        "settings" -> argv.getOrNull(1) == "put" && argv.getOrNull(3) in setOf("show_touches", "pointer_location", "always_finish_activities")
        "cmd" -> argv.getOrNull(1) == "locale"
        "setprop" -> true
        else -> false
    }

    const val USE_SWITCH = "That's a test switch: use dev_switch, so the phone keeps what it was and puts it back."

    /**
     * Whether [setting] can be put back to [before] by CalmOS: a dark mode on its own schedule can't, since the
     * lane may only set yes, no or auto.
     */
    fun canRestore(setting: String, before: String): Boolean = setting != DARK || before in setOf("yes", "no", "auto")

    /**
     * Whether a [LinkError] code from the lane during Restore means the lane is gone (unpaired, unreachable), so the
     * rest waits for it to reconnect. "denied" is the shell policy refusing that one command (a before value it won't
     * set), which only that switch fails on; Restore goes on with the others.
     */
    fun laneLost(errorCode: String): Boolean = errorCode != "denied"

    /**
     * Whether the card offers "Forget the list": something is listed and CalmOS can't put it back, because the lane
     * isn't paired or the last Restore left switches it couldn't put back.
     */
    fun mayForget(listed: Boolean, paired: Boolean, restoreFailed: Boolean): Boolean = listed && (!paired || restoreFailed)

    /** What Restore does with one switch, given what it reads now. */
    sealed interface Step {
        val entry: Entry

        /** Put back [entry]'s "before". */
        data class PutBack(override val entry: Entry) : Step

        /** The person changed it since; it's left as they set it. */
        data class LeftAlone(override val entry: Entry, val current: String) : Step

        /** Already back to "before" (Android forgot it, or the person put it back): nothing to do. */
        data class AlreadyBack(override val entry: Entry) : Step
    }

    /**
     * Restore's steps, newest change first, from what each switch reads now ([current]; null when it couldn't be
     * read, which puts it back anyway).
     */
    fun plan(entries: List<Entry>, current: (Entry) -> String?): List<Step> = entries.asReversed().map { e ->
        val now = current(e)
        when {
            now == null -> Step.PutBack(e)
            same(e.setting, now, e.before) -> Step.AlreadyBack(e)
            same(e.setting, now, e.now) || halfway(e, now) -> Step.PutBack(e)
            else -> Step.LeftAlone(e, now)
        }
    }

    /**
     * The animation scales are three writes: a change (or a Restore) stopped between them leaves each scale at
     * either its "before" or its "now". That is CalmOS's own doing, so it is put back.
     */
    private fun halfway(e: Entry, current: String): Boolean {
        if (e.setting != ANIMATIONS) return false
        val now = current.split(',').map(::number)
        val before = e.before.split(',').map(::number)
        val set = e.now.split(',').map(::number)
        if (now.size != before.size || now.size != set.size) return false
        return now.indices.all { now[it] == before[it] || now[it] == set[it] }
    }

    /** A switch as the notification and card show it, such as "Dark", "Text 1.3×" or "Hindi in Todo". */
    fun label(entry: Entry, physical: Int, appName: (String) -> String = { it }, language: (String) -> String = { it }): String {
        val v = entry.now
        return when (entry.setting) {
            DARK -> when (v) {
                "yes" -> "Dark"
                "no" -> "Light"
                else -> "Dark mode by the phone"
            }
            FONT_SCALE -> "Text ${v}×"
            DENSITY -> densityName(v, physical)?.let { "Display ${it.replaceFirstChar { c -> c.uppercase() }}" } ?: "Display $v dpi"
            APP_LOCALE -> {
                val app = appName(entry.pkg.orEmpty())
                if (v.isEmpty()) "Phone language in $app" else "${language(v)} in $app"
            }
            ANIMATIONS -> v.split(',').first().let { if (it == "0") "Animations off" else "Animations ${it}×" }
            SHOW_TAPS -> if (v == "1") "Show taps" else "Show taps off"
            POINTER_LOCATION -> if (v == "1") "Pointer location" else "Pointer location off"
            DONT_KEEP_ACTIVITIES -> if (v == "1") "Don't keep activities" else "Keep activities"
            LAYOUT_BOUNDS -> if (v == "true") "Layout bounds" else "Layout bounds off"
            else -> entry.key
        }
    }

    /** The notification's line: "Test switches on: Dark, Text 1.3×, Animations off". */
    fun summary(labels: List<String>): String = "Test switches on: ${labels.joinToString(", ")}"

    /** The card's header line: "3 changed · Restore all". */
    fun header(count: Int): String = if (count == 0) "Nothing changed" else "$count changed · Restore all"

    /** Restore's answer for a person or agent, from what each step came to. */
    fun restoreText(putBack: List<String>, leftAlone: List<String>, failed: List<String>): String = buildList {
        if (putBack.isNotEmpty()) add("Undone: ${putBack.joinToString(", ")}.")
        if (leftAlone.isNotEmpty()) add("Left as you set them since: ${leftAlone.joinToString(", ")}.")
        if (failed.isNotEmpty()) add("Couldn't put back: ${failed.joinToString(", ")}.")
        if (isEmpty()) add("Nothing to put back.")
    }.joinToString(" ")
}

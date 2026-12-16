package com.vkpdeveloper.ftw.link

import java.util.Calendar
import java.util.TimeZone

/**
 * The app actions CalmOS knows by heart ([AgentAppActions]): a few jobs in
 * well-known apps, each started in one go with its details filled in, where
 * an app's own shortcuts can't take any. Kept free of Android so the checks
 * and the links they make can be tested.
 *
 * None of them pays, buys, sends or calls: a chat, text or mail opens with
 * its words typed in, the dialer with the number, a calendar event or
 * contact on its form. The last tap is a step like any other, so sends are
 * still counted and payments are still the person's.
 */
internal object AgentAppRecipes {
    const val VIEW = "android.intent.action.VIEW"
    const val DIAL = "android.intent.action.DIAL"
    const val SENDTO = "android.intent.action.SENDTO"
    const val INSERT = "android.intent.action.INSERT"
    const val PHOTO = "android.media.action.STILL_IMAGE_CAMERA"
    const val VIDEO = "android.media.action.VIDEO_CAMERA"

    const val MAPS = "com.google.android.apps.maps"
    const val SPOTIFY = "com.spotify.music"
    const val YT_MUSIC = "com.google.android.apps.youtube.music"
    const val PLAY_STORE = "com.android.vending"
    val WHATSAPP = listOf("com.whatsapp", "com.whatsapp.w4b")

    private const val EVENTS = "content://com.android.calendar/events"
    private const val EVENT_TYPE = "vnd.android.cursor.dir/event"
    private const val RAW_CONTACT_TYPE = "vnd.android.cursor.dir/raw_contact"

    /** Most characters an action's values hold together, and its inputs. */
    const val MAX_VALUES = 10_000
    const val MAX_PARAMS = 10

    /** One input of an action: its name, what it is, whether it must be given, how long it may be. */
    data class Param(val name: String, val about: String, val required: Boolean = false, val max: Int = 500)

    /** What to start, free of Android ([AgentAppActions] makes the intent). Always for one app: [pkg]. */
    data class Launch(
        val action: String,
        val data: String? = null,
        val pkg: String? = null,
        val type: String? = null,
        val cls: String? = null,
        val extras: Map<String, Any> = emptyMap(),
    )

    /**
     * One action: for the apps in [pkgs], or for whichever app takes [probe]
     * (the phone's dialer, mail or calendar app). [build] gets the checked
     * values and the app's package.
     */
    class Recipe(
        val name: String,
        val label: String,
        val params: List<Param>,
        val pkgs: List<String> = emptyList(),
        val probe: Launch? = null,
        val build: (Map<String, String>, String) -> Launch,
    ) {
        val id: String get() = ID_PREFIX + name
    }

    const val ID_PREFIX = "r."

    val ALL: List<Recipe> = listOf(
        Recipe(
            "navigate",
            "Start turn-by-turn navigation to a place",
            listOf(Param("to", "Where to", required = true, max = 300), Param("mode", "drive, walk, bike or two_wheeler", max = 20)),
            pkgs = listOf(MAPS),
        ) { v, pkg -> Launch(VIEW, "google.navigation:q=${enc(v.getValue("to"))}${travel(v["mode"])}", pkg) },
        Recipe(
            "find_place",
            "Find a place on the map",
            listOf(Param("query", "A place, an address or a kind of place", required = true, max = 300)),
            pkgs = listOf(MAPS),
        ) { v, pkg -> Launch(VIEW, "geo:0,0?q=${enc(v.getValue("query"))}", pkg) },
        Recipe(
            "chat",
            "Open a chat with a phone number, with text typed in but not sent",
            listOf(Param("phone", "The number with its country code", required = true, max = 30), Param("text", "Text to type in", max = 2_000)),
            pkgs = WHATSAPP,
        ) { v, pkg ->
            val text = v["text"]?.let { "&text=${enc(it)}" }.orEmpty()
            Launch(VIEW, "https://api.whatsapp.com/send?phone=${phoneDigits(v.getValue("phone"))}$text", pkg)
        },
        Recipe(
            "search",
            "Search for songs, artists, albums or podcasts",
            listOf(Param("query", "What to search for", required = true, max = 300)),
            pkgs = listOf(SPOTIFY),
        ) { v, pkg -> Launch(VIEW, "spotify:search:${enc(v.getValue("query"))}", pkg) },
        Recipe(
            "search",
            "Search for songs, artists or albums",
            listOf(Param("query", "What to search for", required = true, max = 300)),
            pkgs = listOf(YT_MUSIC),
        ) { v, pkg -> Launch(VIEW, "https://music.youtube.com/search?q=${enc(v.getValue("query"))}", pkg) },
        Recipe(
            "app_page",
            "Open an app's page (installing stays the person's step)",
            listOf(Param("pkg", "The app's package name", required = true, max = 200)),
            pkgs = listOf(PLAY_STORE),
        ) { v, pkg ->
            val app = v.getValue("pkg")
            if (!PACKAGE.matches(app)) throw LinkError.failed("\"${AgentRules.cap(app, 60)}\" isn't an app's package name")
            Launch(VIEW, "market://details?id=$app", pkg)
        },
        Recipe(
            "dial",
            "Put a number in the dialer, without calling",
            listOf(Param("number", "The number to dial", required = true, max = 40)),
            probe = Launch(DIAL, "tel:"),
        ) { v, pkg -> Launch(DIAL, "tel:${enc(dialable(v.getValue("number")))}", pkg) },
        Recipe(
            "text",
            "Open a text to a number, with its words typed in but not sent",
            listOf(Param("number", "Who to text", required = true, max = 40), Param("text", "Text to type in", max = 2_000)),
            probe = Launch(SENDTO, "smsto:"),
        ) { v, pkg ->
            val extras = v["text"]?.let { mapOf("sms_body" to it) }.orEmpty()
            Launch(SENDTO, "smsto:${enc(dialable(v.getValue("number")))}", pkg, extras = extras)
        },
        Recipe(
            "compose",
            "Write a mail with its address, subject and words filled in, not sent",
            listOf(Param("to", "Addresses, separated by commas", max = 500), Param("subject", "The subject", max = 300), Param("body", "The mail's words", max = 5_000)),
            probe = Launch(SENDTO, "mailto:"),
        ) { v, pkg -> Launch(SENDTO, mailto(v["to"], v["subject"], v["body"]), pkg) },
        Recipe(
            "new_event",
            "Fill in a new calendar event for the person to save",
            listOf(
                Param("title", "What it is", required = true, max = 200),
                Param("start", "When it starts: YYYY-MM-DD HH:MM, or YYYY-MM-DD for all day", required = true, max = 20),
                Param("end", "When it ends, the same way; an hour after start when left out", max = 20),
                Param("place", "Where", max = 300),
            ),
            probe = Launch(INSERT, EVENTS, type = EVENT_TYPE),
        ) { v, pkg ->
            val start = time(v.getValue("start"), "start")
            val allDay = !start.second
            val end = v["end"]?.let { time(it, "end").first } ?: (start.first + if (allDay) DAY_MS else HOUR_MS)
            if (end < start.first) throw LinkError.failed("end is before start")
            val extras = buildMap<String, Any> {
                put("title", v.getValue("title"))
                put("beginTime", start.first)
                put("endTime", end)
                put("allDay", allDay)
                v["place"]?.let { put("eventLocation", it) }
            }
            Launch(INSERT, EVENTS, pkg, type = EVENT_TYPE, extras = extras)
        },
        Recipe(
            "new_contact",
            "Fill in a new contact for the person to save",
            listOf(Param("name", "Their name", max = 200), Param("phone", "Their number", max = 40), Param("email", "Their address", max = 200)),
            probe = Launch(INSERT, type = RAW_CONTACT_TYPE),
        ) { v, pkg ->
            val extras = buildMap<String, Any> {
                v["name"]?.let { put("name", it) }
                v["phone"]?.let { put("phone", it) }
                v["email"]?.let { put("email", it) }
            }
            Launch(INSERT, type = RAW_CONTACT_TYPE, pkg = pkg, extras = extras)
        },
        Recipe("photo", "Open the camera to take a photo", emptyList(), probe = Launch(PHOTO)) { _, pkg -> Launch(PHOTO, pkg = pkg) },
        Recipe("video", "Open the camera to record a video", emptyList(), probe = Launch(VIDEO)) { _, pkg -> Launch(VIDEO, pkg = pkg) },
    )

    /** The recipes for [pkg]: its own, and those whose [Recipe.probe] it takes ([takes] says which). */
    fun forApp(pkg: String, takes: (Launch) -> Boolean): List<Recipe> =
        ALL.filter { if (it.probe == null) pkg in it.pkgs else takes(it.probe.copy(pkg = pkg)) }

    /**
     * [raw] checked against [params]: each value trimmed, empty ones left
     * out, every required one there, none too long and no name [params]
     * doesn't have. The error names what to send.
     */
    fun check(params: List<Param>, raw: Map<String, String>): Map<String, String> {
        if (raw.size > MAX_PARAMS) throw LinkError.failed("At most $MAX_PARAMS params")
        val byName = params.associateBy { it.name.lowercase() }
        val out = LinkedHashMap<String, String>()
        var total = 0
        for ((key, value) in raw) {
            val param = byName[key.trim().lowercase()] ?: throw LinkError.failed(
                if (params.isEmpty()) "This action takes no params" else "It has no param \"${AgentRules.cap(key, 40)}\". It takes ${params.joinToString { it.name }}.",
            )
            val clean = value.trim()
            if (clean.isEmpty()) continue
            if (clean.length > param.max) throw LinkError.failed("${param.name} is at most ${param.max} characters")
            if (clean.any { it.isISOControl() && it != '\n' && it != '\t' }) throw LinkError.failed("${param.name} has characters it can't take")
            total += clean.length
            out[param.name] = clean
        }
        if (total > MAX_VALUES) throw LinkError.failed("The values are at most $MAX_VALUES characters together")
        params.firstOrNull { it.required && it.name !in out }?.let { throw LinkError.failed("Give ${it.name}: ${it.about}") }
        return out
    }

    // ---- the parts of the links ------------------------------------------------

    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

    /** [text] percent-encoded as UTF-8, every character but letters, digits and -._~ encoded. */
    fun enc(text: String): String {
        val out = StringBuilder()
        for (b in text.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xff
            if ((c in 'a'.code..'z'.code) || (c in 'A'.code..'Z'.code) || (c in '0'.code..'9'.code) || c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code) {
                out.append(c.toChar())
            } else {
                out.append('%').append(HEX[c shr 4]).append(HEX[c and 0xf])
            }
        }
        return out.toString()
    }

    private const val HEX = "0123456789ABCDEF"

    private fun travel(mode: String?): String = when (mode?.trim()?.lowercase()?.replace(' ', '_')) {
        null, "", "drive", "driving", "car" -> ""
        "walk", "walking" -> "&mode=w"
        "bike", "bicycle", "bicycling", "cycling" -> "&mode=b"
        "two_wheeler", "two-wheeler", "motorbike", "scooter" -> "&mode=l"
        else -> throw LinkError.failed("mode is drive, walk, bike or two_wheeler")
    }

    /** A WhatsApp number: its digits, with at least 7 of them. */
    private fun phoneDigits(raw: String): String {
        val digits = raw.filter(Char::isDigit)
        if (digits.length < 7) throw LinkError.failed("Give the number with its country code, such as +91 98765 43210")
        return digits
    }

    /** A number to dial or text: digits, a leading +, * and #. */
    private fun dialable(raw: String): String {
        val trimmed = raw.trim()
        val kept = (if (trimmed.startsWith("+")) "+" else "") + trimmed.filter { it.isDigit() || it == '*' || it == '#' }
        if (kept.count(Char::isDigit) < 2) throw LinkError.failed("Give a number to use")
        return kept
    }

    fun mailto(to: String?, subject: String?, body: String?): String {
        val addresses = to?.split(',', ';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        addresses.firstOrNull { !EMAIL.matches(it) }?.let { throw LinkError.failed("\"${AgentRules.cap(it, 60)}\" isn't a mail address") }
        val query = listOfNotNull(subject?.let { "subject=${enc(it)}" }, body?.let { "body=${enc(it)}" }).joinToString("&")
        return "mailto:" + addresses.joinToString(",") { enc(it).replace("%40", "@") } + if (query.isEmpty()) "" else "?$query"
    }

    private val EMAIL = Regex("[^@\\s,;]+@[^@\\s,;]+\\.[^@\\s,;]+")

    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 86_400_000L
    private val DATE_TIME = Regex("(\\d{4})-(\\d{2})-(\\d{2})(?:[ T](\\d{1,2}):(\\d{2}))?")

    /** "YYYY-MM-DD HH:MM" in [zone], or "YYYY-MM-DD" for a day: the time in ms, and whether it had a time of day. */
    fun time(raw: String, name: String, zone: TimeZone = TimeZone.getDefault()): Pair<Long, Boolean> {
        val m = DATE_TIME.matchEntire(raw.trim()) ?: throw LinkError.failed("$name is YYYY-MM-DD HH:MM, or YYYY-MM-DD for all day")
        val (y, mo, d) = m.destructured.toList().take(3).map { it.toInt() }
        val hour = m.groupValues[4].takeIf { it.isNotEmpty() }?.toInt()
        val minute = m.groupValues[5].takeIf { it.isNotEmpty() }?.toInt()
        if (mo !in 1..12 || d !in 1..31 || (hour != null && hour !in 0..23) || (minute != null && minute !in 0..59)) {
            throw LinkError.failed("$name isn't a real date and time")
        }
        // All-day events are kept in UTC midnight, as calendars expect.
        val cal = Calendar.getInstance(if (hour == null) TimeZone.getTimeZone("UTC") else zone).apply {
            clear()
            isLenient = false
            set(y, mo - 1, d, hour ?: 0, minute ?: 0, 0)
        }
        val ms = runCatching { cal.timeInMillis }.getOrElse { throw LinkError.failed("$name isn't a real date") }
        return ms to (hour != null)
    }
}

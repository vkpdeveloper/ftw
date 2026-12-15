package com.vkpdeveloper.ftw.link

import org.json.JSONObject

/**
 * An `intent` action as the computer asks for it, checked, free of Android so
 * the checks can be tested ([AgentDo.intent] starts it): a timer, an alarm, a
 * web or map link, text shared into an app, a search, or one of a few
 * Settings pages. Never a security, account or permission page.
 */
internal sealed class AgentIntentSpec {
    /** The app it is meant for, when the computer named one. */
    open val pkg: String? get() = null

    data class Timer(val seconds: Int, val message: String?, val show: Boolean) : AgentIntentSpec()

    data class Alarm(val hour: Int, val minutes: Int, val message: String?, val show: Boolean) : AgentIntentSpec()

    data class View(val url: String, override val pkg: String?, val newTab: Boolean) : AgentIntentSpec()

    data class Share(override val pkg: String, val text: String, val subject: String?) : AgentIntentSpec()

    data class Search(val query: String, override val pkg: String?) : AgentIntentSpec()

    data class Page(val page: String) : AgentIntentSpec()

    /** Whether nothing need come to the front: a timer or alarm set without its app. */
    val quiet: Boolean
        get() = (this as? Timer)?.show == false || (this as? Alarm)?.show == false

    companion object {
        const val MAX_SECONDS = 86_400
        const val MAX_MESSAGE = 100
        const val MAX_SHARE = 10_000
        const val MAX_QUERY = 2_000
        /**
         * The computer sends links already percent-encoded: its longest input
         * (a 4,000-character open_link url) can grow to 9 characters for each
         * one (a 3-byte UTF-8 character, %XX three times), so about 36,000.
         */
        const val MAX_URL = 40_000
        val SCHEMES = setOf("http", "https", "geo")
        val PAGES = listOf("about", "wifi", "bluetooth", "display", "sound", "battery", "storage", "date", "language", "apps", "main")
        val KINDS = listOf("timer", "alarm", "view", "share", "search", "settings")
        private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

        fun parse(m: JSONObject): AgentIntentSpec = when (val kind = string(m, "kind")?.lowercase()) {
            "timer" -> Timer(whole(m, "seconds", 1, MAX_SECONDS), message(m), m.optBoolean("show", true))
            "alarm" -> Alarm(whole(m, "hour", 0, 23), whole(m, "minutes", 0, 59), message(m), m.optBoolean("show", true))
            "view" -> View(url(m), pkg(m, required = false), m.optBoolean("new_tab", false))
            "share" -> Share(
                pkg(m, required = true) ?: throw LinkError.failed("Say which app to share into: pkg"),
                capped(m, "text", MAX_SHARE) ?: throw LinkError.failed("Say the text to share"),
                capped(m, "subject", MAX_MESSAGE),
            )
            "search" -> Search(capped(m, "query", MAX_QUERY) ?: throw LinkError.failed("Say what to search for: query"), pkg(m, required = false))
            "settings" -> {
                val page = string(m, "page")?.lowercase()
                if (page == null || page !in PAGES) throw LinkError.failed("Say which Settings page: ${PAGES.joinToString()}")
                Page(page)
            }
            null -> throw LinkError.failed("Say which kind: ${KINDS.joinToString()}")
            else -> throw LinkError.failed("This phone does not know the kind \"${AgentRules.cap(kind, 30)}\". Use ${KINDS.joinToString()}.")
        }

        /** A string field, trimmed; null when missing, null or empty. */
        private fun string(m: JSONObject, key: String): String? {
            val value = m.opt(key)
            if (value == null || value == JSONObject.NULL) return null
            return value.toString().trim().ifEmpty { null }
        }

        private fun capped(m: JSONObject, key: String, max: Int): String? {
            val value = string(m, key) ?: return null
            if (value.length > max) throw LinkError.failed("$key is at most $max characters")
            return value
        }

        private fun message(m: JSONObject): String? = capped(m, "message", MAX_MESSAGE)

        private fun whole(m: JSONObject, key: String, min: Int, max: Int): Int {
            val n = when (val value = m.opt(key)) {
                is Number -> value.toDouble()
                is String -> value.trim().toDoubleOrNull()
                else -> null
            }
            if (n == null || !n.isFinite() || n != Math.floor(n) || n < min || n > max) {
                throw LinkError.failed("Say $key, a whole number from $min to $max")
            }
            return n.toInt()
        }

        private fun pkg(m: JSONObject, required: Boolean): String? {
            val pkg = string(m, "pkg") ?: return if (required) throw LinkError.failed("Say which app: pkg") else null
            if (pkg.length > 200 || !PACKAGE.matches(pkg)) throw LinkError.failed("\"${AgentRules.cap(pkg, 60)}\" isn't an app's package name")
            return pkg
        }

        private fun url(m: JSONObject): String {
            val url = string(m, "url") ?: throw LinkError.failed("Say the url to open")
            if (url.length > MAX_URL) throw LinkError.failed("url is at most $MAX_URL characters")
            if (!schemeAllowed(url)) throw LinkError.failed("Only http, https and geo links open this way")
            return url
        }

        /** Whether [url] is an http or https link with a host, or a geo: link, with no spaces or control characters. */
        fun schemeAllowed(url: String): Boolean {
            if (url.any { it.isWhitespace() || it.isISOControl() }) return false
            val colon = url.indexOf(':')
            if (colon <= 0) return false
            val scheme = url.substring(0, colon).lowercase()
            if (scheme !in SCHEMES) return false
            val rest = url.substring(colon + 1)
            if (scheme == "geo") return rest.isNotEmpty()
            if (!rest.startsWith("//")) return false
            val host = rest.substring(2).substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
            return host.isNotEmpty() && !host.startsWith(":")
        }
    }
}

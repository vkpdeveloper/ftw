package com.vkpdeveloper.ftw.links

/** Pure URL helpers for saved links. No android.net.Uri so they run in unit tests. */
object LinkUrls {
    // Optional http(s) scheme, a dotted host ending in a letters-only TLD, an
    // optional port, then anything without spaces. "1.5" or "e.g" are not links.
    private val URL = Regex(
        "^(https?://)?((?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,63})(:\\d{1,5})?([/?#]\\S*)?$",
        RegexOption.IGNORE_CASE,
    )

    fun isUrl(text: String): Boolean = URL.matches(text.trim())

    /**
     * Adds https:// when there's no scheme, lowercases scheme and host and
     * drops a bare trailing "/". Paths and queries keep their case.
     * Returns the trimmed input unchanged when it isn't a URL.
     */
    fun normalize(text: String): String {
        val trimmed = text.trim()
        val match = URL.matchEntire(trimmed) ?: return trimmed
        val (scheme, host, port, rest) = match.destructured
        return scheme.lowercase().ifEmpty { "https://" } + host.lowercase() + port + rest.takeUnless { it == "/" }.orEmpty()
    }

    /** Host without a leading "www.", lowercased. Empty when [url] isn't a URL. */
    fun host(url: String): String =
        URL.matchEntire(url.trim())?.groupValues?.get(2)?.lowercase()?.removePrefix("www.").orEmpty()

    /** Path only, without query or fragment. "" for a root URL. */
    fun path(url: String): String {
        val rest = URL.matchEntire(url.trim())?.groupValues?.get(4).orEmpty()
        return rest.substringBefore('?').substringBefore('#').let { if (it == "/") "" else it }
    }

    fun pathSegments(url: String): List<String> = path(url).split('/').filter { it.isNotEmpty() }

    /** Two URLs point at the same place once normalised. */
    fun same(a: String, b: String): Boolean = normalize(a).trimEnd('/') == normalize(b).trimEnd('/')
}

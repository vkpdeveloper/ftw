package com.vkpdeveloper.ftw.links

import com.vkpdeveloper.ftw.helper.SearchMatcher

/** Picks the name a new link is saved under. Pure, so it's unit tested. */
object LinkNames {
    const val MAX_LENGTH = 40

    // " - ", " | ", " · ", " • ", " – ", " — " and " :: " split a page title from its site name.
    private val TITLE_SEPARATORS = Regex("\\s+[-|·•–—]\\s+|\\s+::\\s+")

    // First path segments on social sites that are pages, not people.
    private val NOT_HANDLES = setOf(
        "home", "explore", "search", "i", "p", "reel", "reels", "stories", "tv", "watch",
        "settings", "notifications", "messages", "hashtag", "share", "intent",
    )

    // First path segments on code hosts that are pages, not owners.
    private val NOT_OWNERS = setOf(
        "orgs", "settings", "notifications", "explore", "marketplace", "topics", "trending",
        "pulls", "issues", "search", "login", "new", "sponsors", "dashboard",
    )

    /**
     * Best name for [url]: a name read from the path on known platforms
     * (a GitHub repo, a subreddit, a handle), else the cleaned page [title],
     * else the platform's name, else the site's own name.
     */
    fun detect(url: String, title: String?): String {
        val platform = LinkPlatforms.forUrl(url)
        val name = fromPath(url, platform)
            ?: cleanTitle(title, url, platform)
            ?: platform?.name
            ?: siteName(url)
        return name.take(MAX_LENGTH).trim()
    }

    /** A name taken from the URL's path on platforms with a known layout. */
    fun fromPath(url: String, platform: LinkPlatform? = LinkPlatforms.forUrl(url)): String? {
        val segments = LinkUrls.pathSegments(url)
        val first = segments.getOrNull(0) ?: return null
        val host = LinkUrls.host(url)
        return when (platform?.name) {
            // github.com/owner/repo → repo, github.com/owner → owner.
            "GitHub", "GitLab", "Bitbucket" -> when {
                host != platform.domains.first() -> null
                first.lowercase() in NOT_OWNERS -> null
                else -> (segments.getOrNull(1) ?: first).removeSuffix(".git")
            }
            "Reddit" -> {
                val second = segments.getOrNull(1)
                if (second != null && first in setOf("r", "u", "user")) "${if (first == "r") "r" else "u"}/$second" else null
            }
            "YouTube", "Medium", "TikTok", "Threads" -> first.takeIf { it.startsWith("@") && it.length > 1 }
            "X", "Instagram" -> when {
                first.lowercase() in NOT_HANDLES -> null
                else -> "@" + first.removePrefix("@")
            }
            else -> null
        }
    }

    /**
     * The page title without the site's name, entities decoded and spaces
     * collapsed. Null when there's nothing useful (blank, or the URL itself,
     * which is what the title fetch hands back on failure). On a site's home
     * page the part naming the site is kept; elsewhere it's dropped.
     */
    fun cleanTitle(title: String?, url: String, platform: LinkPlatform? = LinkPlatforms.forUrl(url)): String? {
        if (title.isNullOrBlank()) return null
        val text = decodeEntities(title).replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty() || LinkUrls.isUrl(text) || LinkUrls.same(text, url)) return null

        val parts = text.split(TITLE_SEPARATORS).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size <= 1) return shorten(text)

        val siteNames = listOfNotNull(platform?.name, siteName(url)).map(SearchMatcher::compact)
        fun namesSite(part: String): Boolean {
            val compact = SearchMatcher.compact(part)
            return compact.length >= 2 && siteNames.any { it == compact || it.startsWith(compact) || compact.startsWith(it) }
        }
        val isHome = LinkUrls.path(url).isEmpty()
        val chosen = if (isHome) {
            parts.firstOrNull(::namesSite) ?: parts.first()
        } else {
            parts.firstOrNull { !namesSite(it) } ?: parts.first()
        }
        return shorten(chosen)
    }

    /** "blog.example.co.uk" → "Example". */
    fun siteName(url: String): String {
        val labels = LinkUrls.host(url).split('.').filter { it.isNotEmpty() }
        if (labels.isEmpty()) return url.trim()
        val secondLevel = setOf("co", "com", "org", "net", "ac", "gov", "edu")
        val name = when {
            labels.size >= 3 && labels[labels.size - 2] in secondLevel && labels.last().length == 2 -> labels[labels.size - 3]
            labels.size >= 2 -> labels[labels.size - 2]
            else -> labels.first()
        }
        return name.replaceFirstChar { it.uppercase() }
    }

    private fun shorten(text: String): String {
        if (text.length <= MAX_LENGTH) return text
        val cut = text.take(MAX_LENGTH)
        val lastSpace = cut.lastIndexOf(' ')
        return (if (lastSpace > MAX_LENGTH / 2) cut.take(lastSpace) else cut).trimEnd(' ', ',', ':', ';')
    }

    private val NUMERIC_ENTITY = Regex("&#(x[0-9a-fA-F]+|\\d+);")

    private fun decodeEntities(text: String): String = text
        .replace(NUMERIC_ENTITY) { match ->
            val value = match.groupValues[1]
            val code = if (value.startsWith("x")) value.drop(1).toIntOrNull(16) else value.toIntOrNull()
            code?.let { String(Character.toChars(it)) } ?: match.value
        }
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
}

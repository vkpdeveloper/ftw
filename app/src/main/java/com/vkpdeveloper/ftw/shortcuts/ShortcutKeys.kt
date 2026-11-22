package com.vkpdeveloper.ftw.shortcuts

/**
 * A pinned shortcut is stored in an Essentials slot's package field (and
 * counted for drawer ranking) as `shortcut:<package>/<id>`. Package names
 * never contain ':' or '/', so the first '/' always ends the package and the
 * id can be anything, URLs included.
 */
object ShortcutKeys {
    private const val PREFIX = "shortcut:"

    fun encode(pkg: String, id: String): String = "$PREFIX$pkg/$id"

    /** The (package, shortcut id) behind [value], or null when it isn't a shortcut key. */
    fun decode(value: String): Pair<String, String>? {
        if (!value.startsWith(PREFIX)) return null
        val rest = value.removePrefix(PREFIX)
        val slash = rest.indexOf('/')
        if (slash <= 0 || slash == rest.lastIndex) return null
        return rest.substring(0, slash) to rest.substring(slash + 1)
    }
}

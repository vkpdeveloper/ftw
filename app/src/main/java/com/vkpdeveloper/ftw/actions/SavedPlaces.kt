package com.vkpdeveloper.ftw.actions

import android.content.Context
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryEntry
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository

/**
 * "home" and "office" as the user saved them in memory, so "navigate to
 * office" fills in the real address. Cached for the drawer, which can't
 * wait on a file read while typing.
 */
object SavedPlaces {
    data class Place(val address: String, val spoken: String)

    @Volatile private var cache: Map<String, String> = emptyMap()
    @Volatile private var loadedAt = 0L

    /** "home" or "work" for words that mean one of them, else null. */
    fun kindOf(asked: String): String? = when (asked.trim().lowercase().removePrefix("my ").removePrefix("the ")) {
        "home", "house" -> "home"
        "office", "work", "workplace" -> "work"
        else -> null
    }

    fun cached(asked: String): Place {
        val address = kindOf(asked)?.let { cache[it] }
        return Place(address ?: asked.trim(), asked.trim())
    }

    suspend fun resolve(context: Context, asked: String): Place {
        if (kindOf(asked) != null) refresh(context, force = true)
        return cached(asked)
    }

    suspend fun refresh(context: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - loadedAt < 60_000) return
        loadedAt = now
        val entries = runCatching { MemoryRepository(context.applicationContext).recall("home house work office address location place", 20) }
            .getOrDefault(emptyList())
        cache = listOf("home", "work").mapNotNull { kind -> pick(entries, kind)?.let { kind to it } }.toMap()
    }

    internal fun pick(entries: List<MemoryEntry>, kind: String): String? = entries.firstOrNull { entry ->
        val key = entry.key.lowercase()
        val names = if (kind == "work") listOf("work", "office") else listOf("home", "house")
        names.any { key.contains(it) } && listOf("address", "location", "place").any { key.contains(it) }
    }?.answer?.trim()?.takeIf { it.isNotEmpty() }
}

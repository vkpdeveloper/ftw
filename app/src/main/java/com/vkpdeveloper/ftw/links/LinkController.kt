package com.vkpdeveloper.ftw.links

import android.content.Context
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A saved link: shown in the drawer with apps and pinnable to Essentials. */
data class SavedLink(
    val id: String,
    val name: String,
    val url: String,
)

/**
 * Single funnel for saved links. [Prefs.savedLinksJson] is the live store
 * (its change mirrors into `config.json`); [links] is the in-memory copy the
 * drawer and home observe.
 */
object LinkController {
    /**
     * Essentials slots hold a link as this prefix plus its id in the package
     * field. Package names never contain ':' so it can't clash with an app.
     */
    private const val ESSENTIAL_PREFIX = "link:"

    private val state = MutableStateFlow<List<SavedLink>>(emptyList())
    val links: StateFlow<List<SavedLink>> = state

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            state.value = parse(Prefs(context.applicationContext).savedLinksJson)
            loaded = true
        }
    }

    fun all(context: Context): List<SavedLink> {
        ensureLoaded(context)
        return state.value
    }

    fun find(context: Context, id: String): SavedLink? = all(context).firstOrNull { it.id == id }

    fun findByUrl(context: Context, url: String): SavedLink? = all(context).firstOrNull { LinkUrls.same(it.url, url) }

    fun add(context: Context, name: String, url: String): SavedLink {
        val link = SavedLink(UUID.randomUUID().toString(), name.trim(), LinkUrls.normalize(url))
        write(context, all(context) + link)
        com.vkpdeveloper.ftw.index.LinkSummaries.onSaved(context, link)
        return link
    }

    fun update(context: Context, link: SavedLink) {
        val cleaned = link.copy(name = link.name.trim(), url = LinkUrls.normalize(link.url))
        val before = find(context, link.id)
        write(context, all(context).map { if (it.id == link.id) cleaned else it })
        if (before == null || before.url != cleaned.url || before.name != cleaned.name) {
            com.vkpdeveloper.ftw.index.LinkSummaries.onSaved(context, cleaned)
        }
    }

    /** Removes the link. Home drops its Essentials slot the next time it reads them. */
    fun delete(context: Context, id: String) {
        write(context, all(context).filterNot { it.id == id })
        com.vkpdeveloper.ftw.index.LinkSummaries.onDeleted(context, id)
    }

    /** Replaces every link with the ones from `config.json`. */
    fun applyFromConfig(prefs: Prefs, links: List<SavedLink>) {
        prefs.savedLinksJson = serialize(links)
        state.value = links
        loaded = true
    }

    fun essentialKey(id: String): String = ESSENTIAL_PREFIX + id

    /** The link id behind an Essentials package value, or null for an app. */
    fun idFromEssentialKey(pkg: String): String? = pkg.takeIf { it.startsWith(ESSENTIAL_PREFIX) }?.removePrefix(ESSENTIAL_PREFIX)

    private fun write(context: Context, links: List<SavedLink>) {
        state.value = links
        Prefs(context.applicationContext).savedLinksJson = serialize(links)
    }

    fun parse(json: String): List<SavedLink> {
        if (json.isBlank()) return emptyList()
        return runCatching { fromJson(JSONArray(json)) }.getOrDefault(emptyList())
    }

    fun fromJson(array: JSONArray): List<SavedLink> = (0 until array.length()).mapNotNull { i ->
        val obj = array.optJSONObject(i) ?: return@mapNotNull null
        val id = obj.optString("id")
        val url = obj.optString("url")
        if (id.isBlank() || url.isBlank()) return@mapNotNull null
        SavedLink(id, obj.optString("name").ifBlank { LinkNames.siteName(url) }, url)
    }

    fun toJson(links: List<SavedLink>): JSONArray = JSONArray().apply {
        links.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url)) }
    }

    /** Always a JSON array, so an emptied list reads as "set" rather than "never set". */
    fun serialize(links: List<SavedLink>): String = toJson(links).toString()
}

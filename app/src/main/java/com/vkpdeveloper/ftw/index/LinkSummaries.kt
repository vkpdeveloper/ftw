package com.vkpdeveloper.ftw.index

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.AiTier
import com.vkpdeveloper.ftw.briefs.LifeAi
import com.vkpdeveloper.ftw.links.SavedLink
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request

/** Turns a page's HTML into the few words worth keeping. */
object PageText {
    private const val MAX_TEXT = 4_000

    data class Page(val title: String, val description: String, val text: String)

    fun read(html: String): Page {
        val title = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.get(1)?.let(::clean).orEmpty()
        val description = meta(html, "og:description") ?: meta(html, "description") ?: ""
        val text = clean(
            html.replace(Regex("""<(script|style|noscript|svg|nav|footer|header)\b.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
                .replace(Regex("<[^>]+>"), " "),
        ).take(MAX_TEXT)
        return Page(title, description, text)
    }

    private fun meta(html: String, name: String): String? {
        val tag = Regex("""<meta\b[^>]*(?:name|property)\s*=\s*["']${Regex.escape(name)}["'][^>]*>""", RegexOption.IGNORE_CASE).find(html)?.value
            ?: return null
        return Regex("""content\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)?.let(::clean)
            ?.takeIf { it.isNotBlank() }
    }

    private fun clean(text: String) = text
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
        .replace("&lt;", "<").replace("&gt;", ">")
        .replace(Regex("&#?\\w+;"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
}

/**
 * N70: when a link is saved with AI on, FTW reads the page once and keeps a
 * one-line summary and keywords in the [PersonalIndex], so the link turns
 * up in search by what it's about, not just its name. With AI off nothing
 * is fetched.
 */
object LinkSummaries {
    private const val MAX_BYTES = 1_000_000L
    private const val INSTRUCTIONS =
        "Summarize this saved web page in one plain sentence, then a line 'Keywords:' with up to 6 words people would search for it by. No preamble."

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client by lazy {
        OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).followRedirects(true).build()
    }

    fun onSaved(context: Context, link: SavedLink) {
        val app = context.applicationContext
        if (!AiGate.isOn(app)) return
        scope.launch { runCatching { summarize(app, link) } }
    }

    fun onDeleted(context: Context, id: String) {
        val app = context.applicationContext
        scope.launch { runCatching { PersonalIndex.remove(app, IndexSource.LINK, id) } }
    }

    private suspend fun summarize(context: Context, link: SavedLink) {
        val html = client.newCall(Request.Builder().url(link.url).header("User-Agent", "Mozilla/5.0 (Android) FTW").build()).execute().use { response ->
            val body = response.body ?: return
            if (!response.isSuccessful || body.contentType()?.subtype?.contains("html") == false) return
            body.source().apply { request(MAX_BYTES) }.buffer.clone().readUtf8()
        }
        val page = PageText.read(html)
        val fallback = listOf(page.title, page.description).filter { it.isNotBlank() }.distinct().joinToString(". ")
        val summary = if (page.text.length > 200 && AiGate.allows(context, AiScope.MEMORY)) {
            LifeAi.text(
                context,
                "link",
                INSTRUCTIONS,
                "${page.title}\n${page.description}\n\n${page.text}",
                AiSurface.BACKGROUND,
                AiTier.QUICK,
                timeoutMs = 20_000L,
            )
        } else null
        val body = listOfNotNull(summary, fallback.takeIf { it.isNotBlank() }, link.url).joinToString("\n")
        PersonalIndex.put(context, IndexSource.LINK, link.id, link.name, body, System.currentTimeMillis())
    }
}

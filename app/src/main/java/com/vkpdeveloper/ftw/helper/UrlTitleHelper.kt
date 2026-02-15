package com.vkpdeveloper.ftw.helper

import android.content.Context
import android.os.Build
import android.webkit.WebSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

class UrlTitleHelper(private val context: Context) {

    companion object {
        private val URL_WITH_PROTOCOL_REGEX = Regex(
            "^https?://[\\w\\-\\.]+(:\\d+)?(/.*)?$",
            RegexOption.IGNORE_CASE
        )

        private val URL_WITHOUT_PROTOCOL_REGEX = Regex(
            "^(www\\.)?[\\w\\-\\.]+(\\.\\w+)+(/.*)?$",
            RegexOption.IGNORE_CASE
        )

        private const val MAX_REDIRECTS = 3
    }

    private val titleCache = TitleCache(context)
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val userAgent: String by lazy {
        WebSettings.getDefaultUserAgent(context)
    }

    fun isUrl(query: String): Boolean {
        val trimmed = query.trim()
        return URL_WITH_PROTOCOL_REGEX.matches(trimmed) || URL_WITHOUT_PROTOCOL_REGEX.matches(trimmed)
    }

    fun normalizeUrl(query: String): String {
        val trimmed = query.trim()
        return if (URL_WITH_PROTOCOL_REGEX.matches(trimmed)) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    fun getCachedTitle(url: String): String? {
        val normalized = normalizeUrl(url)
        return titleCache.get(normalized)
    }

    suspend fun fetchTitle(url: String): String = withContext(Dispatchers.IO) {
        val normalizedUrl = normalizeUrl(url)
        try {
            titleCache.get(normalizedUrl)?.let { return@withContext it }

            val title = fetchWithRedirects(normalizedUrl)

            titleCache.put(normalizedUrl, title)
            title.ifEmpty { url }
        } catch (e: Exception) {
            e.printStackTrace()
            url
        }
    }

    private fun buildRequest(url: String): Request {
        return Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Accept-Encoding", "gzip, deflate")
            .header("Connection", "keep-alive")
            .header("Upgrade-Insecure-Requests", "1")
            .build()
    }

    private fun fetchWithRedirects(url: String): String {
        var currentUrl = url
        var redirectCount = 0

        while (redirectCount < MAX_REDIRECTS) {
            val request = buildRequest(currentUrl)

            val response: Response = client.newCall(request).execute()
            val responseCode = response.code

            if (responseCode in 300..399) {
                val newLocation = response.header("Location")
                if (newLocation != null) {
                    currentUrl = resolveRedirectUrl(currentUrl, newLocation)
                    redirectCount++
                    response.close()
                    continue
                }
            }

            val html = response.body?.string() ?: ""
            response.close()
            return parseTitle(html)
        }

        val request = buildRequest(currentUrl)
        val response = client.newCall(request).execute()
        val html = response.body?.string() ?: ""
        response.close()
        return parseTitle(html)
    }

    private fun resolveRedirectUrl(currentUrl: String, location: String): String {
        return if (location.startsWith("http://") || location.startsWith("https://")) {
            location
        } else if (location.startsWith("/")) {
            val baseUrl = Regex("^(https?://[^/]+)").find(currentUrl)?.groupValues?.get(1) ?: currentUrl
            "$baseUrl$location"
        } else {
            val baseUrl = currentUrl.substringBeforeLast("/")
            "$baseUrl/$location"
        }
    }

    private fun parseTitle(html: String): String {
        val ogTitleRegex = Regex(
            """<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
        ogTitleRegex.find(html)?.groupValues?.getOrNull(1)?.let { return it.trim() }

        val ogTitleReversedRegex = Regex(
            """<meta[^>]*content=["']([^"']+)["'][^>]*property=["']og:title["']""",
            RegexOption.IGNORE_CASE
        )
        ogTitleReversedRegex.find(html)?.groupValues?.getOrNull(1)?.let { return it.trim() }

        val titleRegex = Regex(
            """<title[^>]*>([^<]+)</title>""",
            RegexOption.IGNORE_CASE
        )
        titleRegex.find(html)?.groupValues?.getOrNull(1)?.let { return it.trim() }

        return ""
    }
}

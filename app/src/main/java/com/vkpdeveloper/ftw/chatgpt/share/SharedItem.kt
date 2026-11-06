package com.vkpdeveloper.ftw.chatgpt.share

import android.net.Uri
import com.vkpdeveloper.ftw.links.LinkUrls

/** What another app handed FTW through the share sheet (N21, C18). */
sealed interface SharedItem {
    /** A link, with the page title when the sharing app sent one. */
    data class Link(val url: String, val title: String?) : SharedItem

    data class Text(val text: String) : SharedItem

    /** Photos, by content URI; read once, never copied to storage. */
    data class Photos(val uris: List<Uri>) : SharedItem

    companion object {
        const val MAX_PHOTOS = 4
        const val MAX_TEXT = 20_000

        // Words around a link this long or shorter still make it "a shared link"
        // ("Check this out https://..."); longer text is text that happens to hold one.
        private const val LINK_CAPTION = 160
        private val HTTP_URL = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)

        /**
         * Reads SEND / SEND_MULTIPLE extras. Photos win over text when both
         * came, since apps add a caption to a shared photo. Null when there's
         * nothing FTW can use.
         */
        fun from(mimeType: String?, text: String?, subject: String?, streams: List<Uri>): SharedItem? {
            val type = mimeType.orEmpty().lowercase()
            if (type.startsWith("image/") && streams.isNotEmpty()) return Photos(streams.take(MAX_PHOTOS))
            val body = text?.trim().orEmpty()
            if (body.isEmpty()) return null
            val found = HTTP_URL.find(body)?.value
            val url = found?.trimEnd('.', ',', ')', '"', '\'')
            val caption = found?.let { body.replace(it, " ").replace(Regex("\\s+"), " ").trim() }
            if (url != null && caption != null && LinkUrls.isUrl(url) && caption.length <= LINK_CAPTION) {
                val title = subject?.trim()?.takeIf { it.isNotEmpty() && !LinkUrls.isUrl(it) }
                    ?: caption.trim(' ', '-', ':', '|').takeIf { it.isNotEmpty() }
                return Link(LinkUrls.normalize(url), title)
            }
            return Text(body.take(MAX_TEXT))
        }
    }
}

/** The quick answers the share sheet can run, and what each asks for. */
enum class ShareAsk(val label: String, val instructions: String) {
    SUMMARISE(
        "Summarise",
        "Summarise what the user shared in at most four short lines of plain text. No preamble, no markdown.",
    ),
    DESCRIBE(
        "Describe",
        "Describe the photo in a few short plain lines: what it shows and anything worth noticing. No preamble, no markdown.",
    ),
    PULL_OUT_TEXT(
        "Pull out text",
        "Write out all the text in the photo exactly as it appears, keeping line breaks. Nothing else. If there is no text, say so in one line.",
    ),
    QUESTION(
        "Ask about it",
        "Answer the user's question about what they shared, briefly and plainly. No markdown.",
    ),
}

internal object SharePrompts {
    private const val MAX_PAGE = 4_000

    /** The user turn for a link or text; photos ride along as images beside it. */
    fun input(item: SharedItem, ask: ShareAsk, question: String?, page: String?): String = buildString {
        when (item) {
            is SharedItem.Link -> {
                append("Shared link: ").append(item.title ?: LinkUrls.host(item.url)).append('\n').append(item.url)
                if (!page.isNullOrBlank()) append("\n\nPage text:\n").append(page.take(MAX_PAGE))
            }
            is SharedItem.Text -> append("Shared text:\n").append(item.text)
            is SharedItem.Photos -> append(if (item.uris.size == 1) "Shared photo." else "Shared ${item.uris.size} photos.")
        }
        if (ask == ShareAsk.QUESTION && !question.isNullOrBlank()) append("\n\nQuestion: ").append(question.trim())
    }

    /** "Ask about it" and "Continue in chat" open a new chat that starts from this. */
    fun chat(item: SharedItem, ask: ShareAsk?, question: String?, answer: String?): String = buildString {
        when (item) {
            is SharedItem.Link -> append("About this link I shared: ").append(item.title ?: LinkUrls.host(item.url)).append('\n').append(item.url)
            is SharedItem.Text -> append("About this text I shared:\n\n\"").append(item.text.take(MAX_PAGE)).append('"')
            is SharedItem.Photos -> append("About a photo I shared.")
        }
        if (!question.isNullOrBlank()) append("\n\nI asked: ").append(question.trim())
        if (ask != null && !answer.isNullOrBlank()) {
            val said = when (ask) {
                ShareAsk.SUMMARISE -> "You summarised it as"
                ShareAsk.DESCRIBE -> "You described it as"
                ShareAsk.PULL_OUT_TEXT -> "The text in it"
                ShareAsk.QUESTION -> "You said"
            }
            append("\n").append(said).append(": ").append(answer.trim()).append("\n\nTell me more.")
        }
    }

    /** A task names the page, or the link itself when there's no title. */
    fun task(item: SharedItem): String = when (item) {
        is SharedItem.Link -> item.title ?: item.url
        is SharedItem.Text -> item.text.lineSequence().first { it.isNotBlank() }.trim()
        is SharedItem.Photos -> ""
    }
}

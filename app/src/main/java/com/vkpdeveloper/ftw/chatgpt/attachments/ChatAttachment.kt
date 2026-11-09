package com.vkpdeveloper.ftw.chatgpt.attachments

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * A photo or file sent with a user message. [id] is also the stored file's
 * name in app storage (`<uuid>.<ext>`), so the extension carries the type the
 * backend is told. Images are always stored as a downscaled JPEG.
 */
data class ChatAttachment(
    val id: String,
    val kind: Kind,
    val name: String,
    val sizeBytes: Long,
    /** Pixel size of a stored image, so its tile has the right shape before it loads. 0 when unknown. */
    val width: Int = 0,
    val height: Int = 0,
) {
    enum class Kind { IMAGE, FILE }

    val mimeType: String get() = ChatAttachments.mimeForId(id)

    /** "PDF" or "TXT": the short type under a file's name. */
    val typeLabel: String get() = id.substringAfterLast('.', "").uppercase(Locale.US)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("kind", kind.name)
        .put("name", name)
        .put("size", sizeBytes)
        .apply {
            if (width > 0 && height > 0) {
                put("w", width)
                put("h", height)
            }
        }

    companion object {
        fun fromJson(json: JSONObject): ChatAttachment? {
            val id = json.optString("id").takeIf(ChatAttachments::isValidId) ?: return null
            val kind = runCatching { Kind.valueOf(json.optString("kind")) }.getOrNull() ?: return null
            return ChatAttachment(
                id = id,
                kind = kind,
                name = json.optString("name"),
                sizeBytes = json.optLong("size"),
                width = json.optInt("w"),
                height = json.optInt("h"),
            )
        }

        fun listFromJson(array: JSONArray?): List<ChatAttachment> {
            array ?: return emptyList()
            return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(::fromJson) }
        }
    }
}

/**
 * What the chat accepts and how attachments travel. The Codex Responses
 * backend takes `input_image` with a data URL, and `input_file` with a data
 * URL for PDFs and plain text types (checked against the live endpoint:
 * pdf, txt, md, csv and json work; zip is rejected). Nothing else is offered.
 *
 * In the transcript an attachment is only a reference ([REF_PREFIX] + id), so
 * saved chats stay small and the bytes are read from app storage when a
 * request is built ([inline]).
 */
object ChatAttachments {
    const val MAX_PER_MESSAGE = 10
    const val MAX_FILE_BYTES = 20L * 1024 * 1024
    const val IMAGE_MAX_SIDE = 2048
    const val JPEG_QUALITY = 85
    const val REF_PREFIX = "ftw-attachment:"

    /** Types the system file picker shows. Images picked there go the photo route. */
    val PICKER_MIME_TYPES = arrayOf("application/pdf", "text/*", "application/json", "image/*")

    private val MIME_BY_EXT = mapOf(
        "jpg" to "image/jpeg",
        "pdf" to "application/pdf",
        "md" to "text/markdown",
        "csv" to "text/csv",
        "json" to "application/json",
        "txt" to "text/plain",
    )

    private val ID = Regex("^[A-Za-z0-9-]{8,64}\\.(jpg|pdf|md|csv|json|txt)$")

    fun isValidId(id: String): Boolean = ID.matches(id)

    fun mimeForId(id: String): String = MIME_BY_EXT[id.substringAfterLast('.', "")] ?: "text/plain"

    fun isImage(mime: String?): Boolean = mime?.lowercase(Locale.US)?.startsWith("image/") == true

    /**
     * The stored extension for a picked file, or null when the backend can't
     * read it. Pickers often report `application/octet-stream` for text files,
     * so the name's extension decides when the type says nothing useful.
     * Any other `text/` type (code, logs, html) goes as plain text.
     */
    fun fileExtension(mime: String?, name: String): String? {
        val type = mime?.lowercase(Locale.US)?.substringBefore(';')?.trim().orEmpty()
        when (type) {
            "application/pdf" -> return "pdf"
            "text/markdown", "text/x-markdown" -> return "md"
            "text/csv", "text/comma-separated-values" -> return "csv"
            "application/json" -> return "json"
        }
        if (type.startsWith("text/")) return "txt"
        return when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
            "pdf" -> "pdf"
            "md", "markdown" -> "md"
            "csv" -> "csv"
            "json" -> "json"
            "txt", "log", "text" -> "txt"
            else -> null
        }
    }

    /** The content parts for a user message: attachments first, then the text. */
    fun contentParts(text: String, attachments: List<ChatAttachment>): JSONArray {
        val content = JSONArray()
        attachments.forEach { attachment ->
            content.put(
                when (attachment.kind) {
                    ChatAttachment.Kind.IMAGE -> JSONObject()
                        .put("type", "input_image")
                        .put("image_url", REF_PREFIX + attachment.id)
                    ChatAttachment.Kind.FILE -> JSONObject()
                        .put("type", "input_file")
                        .put("filename", attachment.name.ifBlank { attachment.id })
                        .put("file_data", REF_PREFIX + attachment.id)
                },
            )
        }
        if (text.isNotEmpty() || attachments.isEmpty()) {
            content.put(JSONObject().put("type", "input_text").put("text", text))
        }
        return content
    }

    /** Whether a serialized item carries any attachment reference, without parsing it. */
    fun hasRefs(json: String): Boolean = REF_PREFIX in json

    /**
     * Swaps every reference in a message's content for the data URL [load]
     * gives for that id. An attachment that is gone (a chat restored on
     * another phone) becomes a short note, so the request is still valid.
     */
    fun inline(item: JSONObject, load: (String) -> String?): JSONObject {
        val content = item.optJSONArray("content") ?: return item
        val out = JSONArray()
        for (i in 0 until content.length()) {
            val part = content.optJSONObject(i)
            if (part == null) {
                out.put(content.opt(i))
                continue
            }
            val field = when (part.optString("type")) {
                "input_image" -> "image_url"
                "input_file" -> "file_data"
                else -> null
            }
            val ref = field?.let { part.optString(it) }?.takeIf { it.startsWith(REF_PREFIX) }
            if (field == null || ref == null) {
                out.put(part)
                continue
            }
            val dataUrl = load(ref.removePrefix(REF_PREFIX))
            if (dataUrl != null) {
                out.put(JSONObject(part.toString()).put(field, dataUrl))
            } else {
                val what = if (field == "image_url") "A photo" else "The file ${part.optString("filename")}"
                out.put(JSONObject().put("type", "input_text").put("text", "[$what was attached here but is no longer on this phone.]"))
            }
        }
        return JSONObject(item.toString()).put("content", out)
    }

    /** "240 KB", "1.2 MB". */
    fun sizeLabel(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024 -> "${(bytes + 512) / 1024} KB"
        else -> "$bytes B"
    }

    /** The backend's complaints about a sent photo or file, in plain words; null for anything else. */
    fun readableError(message: String): String? {
        val lower = message.lowercase()
        val aboutAttachment = "mime type" in lower || "file data" in lower || "image data" in lower ||
            "image_url" in lower || "input_file" in lower || "input_image" in lower
        return if (aboutAttachment) "Couldn't read an attached photo or file" else null
    }
}

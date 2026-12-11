package com.vkpdeveloper.ftw.link.phone

import java.io.ByteArrayOutputStream

/**
 * Builds an m-send-req PDU (OMA MMS Encapsulation 1.2, WAP-230 WSP encoding):
 * the bytes Android's MMS service sends to the carrier. Plain Kotlin, so it
 * can be tested off the phone.
 *
 * Headers, in the order the spec asks: Message-Type, Transaction-Id,
 * MMS-Version, From (filled in by the carrier), To, Message-Class, Priority,
 * Delivery-Report, Read-Report, then Content-Type last, with a
 * multipart/related body that starts with a SMIL layout.
 */
object MmsPdu {
    class Attachment(val mime: String, val name: String, val bytes: ByteArray)

    // Header field codes, with the high bit set (WAP-209 / OMA-MMS-ENC 7.4).
    private const val H_TO = 0x97
    private const val H_FROM = 0x89
    private const val H_MESSAGE_TYPE = 0x8C
    private const val H_TRANSACTION_ID = 0x98
    private const val H_MMS_VERSION = 0x8D
    private const val H_CONTENT_TYPE = 0x84
    private const val H_MESSAGE_CLASS = 0x8A
    private const val H_PRIORITY = 0x8F
    private const val H_DELIVERY_REPORT = 0x86
    private const val H_READ_REPORT = 0x90
    private const val H_SUBJECT = 0x96

    private const val M_SEND_REQ = 0x80
    private const val MMS_1_2 = 0x92
    private const val INSERT_ADDRESS_TOKEN = 0x81
    private const val CLASS_PERSONAL = 0x80
    private const val PRIORITY_NORMAL = 0x81
    private const val NO = 0x81

    // Content-Type values and parameters (WSP well-known, high bit set).
    private const val MULTIPART_RELATED = 0xB3
    private const val P_TYPE = 0x89
    private const val P_START = 0x8A
    private const val P_CHARSET = 0x81
    private const val P_NAME = 0x85
    private const val UTF_8 = 0xEA

    // Part headers.
    private const val H_CONTENT_LOCATION = 0x8E
    private const val H_CONTENT_ID = 0xC0

    const val SMIL_ID = "<smil>"

    /** Printable ASCII with no spaces, one @ and something either side. */
    private val EMAIL = Regex("[!-?A-~]+@[!-?A-~]+")

    /** A part's type as `type/subtype` in plain ASCII, so it cannot break the part's headers. */
    private val MIME = Regex("[a-z0-9][a-z0-9.+-]*/[a-z0-9][a-z0-9.+-]*")

    /** [mime] lower-cased when it is a plain `type/subtype`, else a generic binary type. */
    fun safeMime(mime: String): String =
        mime.trim().lowercase().substringBefore(';').trim().takeIf { it.length <= 100 && MIME.matches(it) } ?: "application/octet-stream"

    /**
     * [addresses] are phone numbers or email addresses; [text] may be empty
     * when there are attachments. [transactionId] is any unique ASCII token.
     */
    fun sendRequest(addresses: List<String>, text: String, attachments: List<Attachment>, transactionId: String, subject: String? = null): ByteArray {
        require(addresses.isNotEmpty()) { "No one to send to" }
        require(text.isNotBlank() || attachments.isNotEmpty()) { "Nothing to send" }
        val out = ByteArrayOutputStream()
        out.write(H_MESSAGE_TYPE)
        out.write(M_SEND_REQ)
        out.write(H_TRANSACTION_ID)
        textString(out, transactionId)
        out.write(H_MMS_VERSION)
        out.write(MMS_1_2)
        out.write(H_FROM)
        valueLength(out, 1)
        out.write(INSERT_ADDRESS_TOKEN)
        addresses.forEach { address ->
            out.write(H_TO)
            textString(out, recipient(address))
        }
        if (!subject.isNullOrBlank()) {
            out.write(H_SUBJECT)
            encodedString(out, subject)
        }
        out.write(H_MESSAGE_CLASS)
        out.write(CLASS_PERSONAL)
        out.write(H_PRIORITY)
        out.write(PRIORITY_NORMAL)
        out.write(H_DELIVERY_REPORT)
        out.write(NO)
        out.write(H_READ_REPORT)
        out.write(NO)

        val parts = ArrayList<Part>()
        val named = attachments.mapIndexed { index, attachment -> attachment to uniqueName(attachment, index) }
        parts += Part("application/smil", "smil.xml", SMIL_ID, smil(named.map { (a, n) -> a.mime to n }, text.isNotBlank()).toByteArray(Charsets.UTF_8), utf8 = true)
        named.forEach { (attachment, name) -> parts += Part(attachment.mime, name, "<$name>", attachment.bytes, utf8 = false) }
        if (text.isNotBlank()) parts += Part("text/plain", "text.txt", "<text.txt>", text.toByteArray(Charsets.UTF_8), utf8 = true)

        // Content-Type: multipart/related; type="application/smil"; start="<smil>"
        val type = ByteArrayOutputStream()
        type.write(MULTIPART_RELATED)
        type.write(P_START)
        textString(type, SMIL_ID)
        type.write(P_TYPE)
        textString(type, "application/smil")
        out.write(H_CONTENT_TYPE)
        valueLength(out, type.size())
        type.writeTo(out)

        uintvar(out, parts.size.toLong())
        parts.forEach { part ->
            val headers = ByteArrayOutputStream()
            val contentType = ByteArrayOutputStream()
            textString(contentType, part.mime)
            if (part.utf8) {
                contentType.write(P_CHARSET)
                contentType.write(UTF_8)
            }
            contentType.write(P_NAME)
            textString(contentType, part.location)
            valueLength(headers, contentType.size())
            contentType.writeTo(headers)
            headers.write(H_CONTENT_LOCATION)
            textString(headers, part.location)
            headers.write(H_CONTENT_ID)
            quotedString(headers, part.contentId)
            uintvar(out, headers.size().toLong())
            uintvar(out, part.bytes.size.toLong())
            headers.writeTo(out)
            out.write(part.bytes)
        }
        return out.toByteArray()
    }

    private class Part(val mime: String, val location: String, val contentId: String, val bytes: ByteArray, val utf8: Boolean)

    /** Phone numbers go as `+15551234567/TYPE=PLMN`; email addresses as they are. */
    fun recipient(address: String): String {
        val trimmed = address.trim()
        if ('@' in trimmed) {
            // Written as a NUL-ended text-string: a NUL or control byte would end the To
            // header early and let the rest pass as more headers (more recipients).
            require(trimmed.length <= 254 && EMAIL.matches(trimmed)) { "Not an email address: $address" }
            return trimmed
        }
        val digits = trimmed.filterIndexed { i, c -> c.isDigit() || (c == '+' && i == 0) }
        require(digits.any(Char::isDigit)) { "Not a number: $address" }
        return "$digits/TYPE=PLMN"
    }

    /** A plain ASCII file name per attachment, unique in this message, keeping the extension. */
    private fun uniqueName(attachment: Attachment, index: Int): String {
        val ext = attachment.name.substringAfterLast('.', "").lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.take(5)
            .ifBlank { attachment.mime.substringAfter('/').substringBefore(';').filter { it in 'a'..'z' || it in '0'..'9' }.take(5) }
        return if (ext.isBlank()) "part$index" else "part$index.$ext"
    }

    /** Pictures above, the words below; one slide each, as phone texting apps lay them out. */
    fun smil(media: List<Pair<String, String>>, hasText: Boolean): String = buildString {
        append("<smil><head><layout><root-layout/>")
        append("<region id=\"Image\" fit=\"meet\" top=\"0\" left=\"0\" height=\"80%\" width=\"100%\"/>")
        append("<region id=\"Text\" top=\"80%\" left=\"0\" height=\"20%\" width=\"100%\" fit=\"scroll\"/>")
        append("</layout></head><body>")
        media.forEach { (mime, name) ->
            val tag = when {
                mime.startsWith("image/") -> "img"
                mime.startsWith("video/") -> "video"
                mime.startsWith("audio/") -> "audio"
                else -> "ref"
            }
            val region = if (tag == "img" || tag == "video") " region=\"Image\"" else ""
            append("<par dur=\"5000ms\"><$tag src=\"$name\"$region/></par>")
        }
        if (hasText) append("<par dur=\"5000ms\"><text src=\"text.txt\" region=\"Text\"/></par>")
        append("</body></smil>")
    }

    /** Text-string: the bytes and a NUL; a first byte above 127 gets the 0x7F quote. */
    internal fun textString(out: ByteArrayOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isNotEmpty() && (bytes[0].toInt() and 0xFF) > 127) out.write(0x7F)
        out.write(bytes)
        out.write(0)
    }

    /** Quoted-string, for Content-ID: a quote mark, the text and a NUL. */
    private fun quotedString(out: ByteArrayOutputStream, text: String) {
        out.write(0x22)
        out.write(text.toByteArray(Charsets.US_ASCII))
        out.write(0)
    }

    /** Encoded-string-value with UTF-8 as its charset. */
    private fun encodedString(out: ByteArrayOutputStream, text: String) {
        val value = ByteArrayOutputStream()
        value.write(UTF_8)
        textString(value, text)
        valueLength(out, value.size())
        value.writeTo(out)
    }

    /** Value-length: one octet up to 30, else Length-quote (31) and a uintvar. */
    internal fun valueLength(out: ByteArrayOutputStream, length: Int) {
        if (length <= 30) {
            out.write(length)
        } else {
            out.write(31)
            uintvar(out, length.toLong())
        }
    }

    /** Uintvar: seven bits a byte, most significant first, the high bit on all but the last. */
    internal fun uintvar(out: ByteArrayOutputStream, value: Long) {
        require(value >= 0)
        var groups = 1
        while (value ushr (7 * groups) != 0L) groups++
        for (i in groups - 1 downTo 0) {
            val bits = ((value ushr (7 * i)) and 0x7F).toInt()
            out.write(if (i == 0) bits else bits or 0x80)
        }
    }
}

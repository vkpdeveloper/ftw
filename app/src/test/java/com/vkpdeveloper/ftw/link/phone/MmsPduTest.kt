package com.vkpdeveloper.ftw.link.phone

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class MmsPduTest {
    private fun bytes(vararg values: Int) = values.map { it.toByte() }.toByteArray()

    @Test
    fun uintvarSplitsIntoSevenBitGroups() {
        fun encode(value: Long) = ByteArrayOutputStream().also { MmsPdu.uintvar(it, value) }.toByteArray()
        assertArrayEquals(bytes(0x00), encode(0))
        assertArrayEquals(bytes(0x7F), encode(127))
        assertArrayEquals(bytes(0x81, 0x00), encode(128))
        assertArrayEquals(bytes(0x83, 0xFF, 0x7F), encode(65535))
    }

    @Test
    fun valueLengthQuotesPastThirty() {
        fun encode(value: Int) = ByteArrayOutputStream().also { MmsPdu.valueLength(it, value) }.toByteArray()
        assertArrayEquals(bytes(30), encode(30))
        assertArrayEquals(bytes(31, 31), encode(31))
        assertArrayEquals(bytes(31, 0x81, 0x00), encode(128))
    }

    @Test
    fun textStringQuotesHighFirstByte() {
        val out = ByteArrayOutputStream()
        MmsPdu.textString(out, "é")
        assertArrayEquals(bytes(0x7F, 0xC3, 0xA9, 0x00), out.toByteArray())
    }

    @Test
    fun phoneNumbersGetPlmnType() {
        assertEquals("+15551234567/TYPE=PLMN", MmsPdu.recipient("+1 (555) 123-4567"))
        assertEquals("9800000011/TYPE=PLMN", MmsPdu.recipient("98000 00011"))
        assertEquals("a@b.com", MmsPdu.recipient(" a@b.com "))
    }

    @Test
    fun emailCannotSmuggleMoreHeaders() {
        for (bad in listOf("a@b.com\u0000\u0097+15550001111/TYPE=PLMN", "a b@c.com", "a@b@c", "@b.com", "a@")) {
            assertThrows(IllegalArgumentException::class.java) { MmsPdu.recipient(bad) }
        }
    }

    @Test
    fun partTypesArePlainTypeSlashSubtype() {
        assertEquals("image/jpeg", MmsPdu.safeMime("Image/JPEG; name=x"))
        assertEquals("application/octet-stream", MmsPdu.safeMime("image/jpeg\u0000\u008E"))
        assertEquals("application/octet-stream", MmsPdu.safeMime("text"))
        assertEquals("application/octet-stream", MmsPdu.safeMime(""))
    }

    @Test
    fun sendRequestStartsWithTheMandatoryHeaders() {
        val pdu = MmsPdu.sendRequest(listOf("+15551234567", "+15557654321"), "Hi all", emptyList(), "T1")
        // Message-Type m-send-req, Transaction-Id "T1", MMS-Version 1.2, From insert-address.
        assertArrayEquals(bytes(0x8C, 0x80, 0x98, 'T'.code, '1'.code, 0, 0x8D, 0x92, 0x89, 0x01, 0x81), pdu.copyOfRange(0, 11))
        val text = String(pdu, Charsets.ISO_8859_1)
        assertTrue(text.contains("\u0097+15551234567/TYPE=PLMN\u0000\u0097+15557654321/TYPE=PLMN\u0000"))
    }

    @Test
    fun bodyCarriesSmilPicturesAndText() {
        val jpeg = ByteArray(500) { (it % 251).toByte() }
        val pdu = MmsPdu.sendRequest(listOf("5551234567"), "Look", listOf(MmsPdu.Attachment("image/jpeg", "IMG 1.JPG", jpeg)), "T2")
        val parsed = Parsed(pdu)
        assertEquals(3, parsed.parts.size)
        assertEquals("application/smil", parsed.parts[0].mime)
        assertTrue(String(parsed.parts[0].data, Charsets.UTF_8).contains("<img src=\"part0.jpg\" region=\"Image\"/>"))
        assertEquals("image/jpeg", parsed.parts[1].mime)
        assertArrayEquals(jpeg, parsed.parts[1].data)
        assertEquals("text/plain", parsed.parts[2].mime)
        assertEquals("Look", String(parsed.parts[2].data, Charsets.UTF_8))
    }

    /** Just enough of a decoder to find the body: skips headers up to Content-Type, then reads the parts. */
    private class Parsed(private val pdu: ByteArray) {
        class Part(val mime: String, val data: ByteArray)

        private var at = 0
        val parts = ArrayList<Part>()

        private fun byte() = pdu[at++].toInt() and 0xFF
        private fun uintvar(): Int {
            var value = 0
            while (true) {
                val b = byte()
                value = (value shl 7) or (b and 0x7F)
                if (b and 0x80 == 0) return value
            }
        }
        private fun skip(count: Int) {
            at += count
        }
        private fun valueLength(): Int = byte().let { if (it == 31) uintvar() else it }
        private fun text(): String {
            val start = at
            while (pdu[at] != 0.toByte()) at++
            return String(pdu, start, at++ - start, Charsets.UTF_8)
        }

        init {
            // Walk the headers: every one before Content-Type is a code and one known-shape value.
            while (true) {
                when (val header = byte()) {
                    0x8C, 0x8D, 0x8A, 0x8F, 0x86, 0x90 -> byte()
                    0x98, 0x97 -> text()
                    0x89 -> skip(valueLength())
                    0x84 -> { skip(valueLength()); break }
                    else -> error("Unexpected header 0x${header.toString(16)}")
                }
            }
            repeat(uintvar()) {
                val headersLength = uintvar()
                val dataLength = uintvar()
                val headersEnd = at + headersLength
                valueLength()
                val mime = text()
                at = headersEnd
                parts += Part(mime, pdu.copyOfRange(at, at + dataLength))
                at += dataLength
            }
            check(at == pdu.size) { "Trailing bytes" }
        }
    }
}

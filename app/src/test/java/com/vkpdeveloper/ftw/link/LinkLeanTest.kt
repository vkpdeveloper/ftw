package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.LinkWire.hex
import com.vkpdeveloper.ftw.link.LinkWire.unhex
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.zip.Deflater

class LinkLeanTest {

    // The same 2147-byte calllog.list reply, raw-DEFLATE compressed by Node's zlib (deflateRawSync)
    // and by java.util.zip.Deflater(DEFAULT_COMPRESSION, nowrap = true), each as one KIND_JSON_Z plaintext.
    // apps/desktop/test/lean.test.ts holds the same two.
    private val nodeFrame = "049d954b6ac3301040af62665b2ff499d1c7dbae4a6917dd962e94540d26b15d9c6411428e51e8157a8edea42729f9404c8b" +
        "3391b493300ff11e636d610515747328a18f50e912a661b15842f5bc8576dd4c620f15dc78597887240aa9841050421b9a08" +
        "153cc4d887e26e137b2861b579df9f35f572195ff7fb7aff8db486c8a138ac5d3946d5f64cbd0f93ba2f9e427786d6edb46b" +
        "ea76f6072b90c15a3c636fc3dbf757f1f3f9513c867a70e16ebd9a75ffd8d6b8cb6c2965ba08ab1543459721c278c3601de5" +
        "8a3047f4385b29952ec228269d229f21821c534d79932b828869a7b54e17419249a7adc81081470fe3581436570422d30e11" +
        "d345a060d2a1931922b465aa9174b922b466da1151ba087d2c7781ea55860865986a46f95c114a31ed8c31e922a467d259a1" +
        "33444862aa5914b9220eefe345b61d8cddb522c4e9fd1ca53a3918b8ab4588d34f621c4b83894b13214e26762fbb5f"
    private val javaFrame = "049dd1cf4ac34010c7f157097b358799ddd97fbd7a12d18357f1b0adb1049b4492f4504a1f43f0157c0edfc427712b4245d1" +
        "6127b7a6c38ff0f9eed5ac166a7854b51a1bb530b55aa5cd66528bdbbdeab7ddb219f3df6711ab18c842851a00f26d9fba7c" +
        "adae9a664cd5c52e5fd56ade3d1ddf75ed3435f7c7dfedf106bdb336107c3e87faaf55e34fab9769d98ed54d1a4ea36dbf1a" +
        "bab65fff980562663d9d66cfd3c3db6bf5fef25c5da7f6db070fdb793dfcdaf62efcbf8d88e510de6866958200c245c7cc06" +
        "2b85708e69979f7208a79974da4601840d4c351d9d14c25aa69d31a61cc22293ce7810405060aa1178290411d32e1f944310" +
        "30e928a000c278a69ac5208530866997f396431860d2d9a80510da31d59c8e5208ad9976ceb972088c4c3a0f46008196a9e6" +
        "09a410a89976defb7208084cba8024800062aa058b5208f89238dc1d3e00"
    private val jsonSha256 = "359624ea63bb12514bb82cbaf9d26c29265c0ee16035eb79e5ce99342f420e60"

    private fun sha256(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun body(frame: String): ByteArray = unhex(frame).let { it.copyOfRange(1, it.size) }

    @Test
    fun inflatesNodeAndJavaFrames() {
        for (frame in listOf(nodeFrame, javaFrame)) {
            assertEquals(LinkWire.KIND_JSON_Z, unhex(frame)[0])
            val json = LinkWire.inflate(body(frame), 16 shl 20)!!
            assertEquals(jsonSha256, sha256(json))
            val message = JSONObject(String(json, Charsets.UTF_8))
            assertEquals(3, message.getInt("re"))
            assertEquals(24, message.getJSONArray("calls").length())
            assertEquals("Caf\u00e9 \u2615 Nair", message.getJSONArray("calls").getJSONObject(2).getString("name"))
        }
    }

    @Test
    fun splitsCompressedJsonIntoPartsEndingWithZ() {
        val json = unhex(nodeFrame).let { LinkWire.inflate(it.copyOfRange(1, it.size), 16 shl 20)!! }
        val plains = LinkWire.jsonPlains(json, compress = true, room = 100)
        assertTrue(plains.size > 1)
        assertTrue(plains.dropLast(1).all { it[0] == LinkWire.KIND_JSON_PART && it.size == 101 })
        assertEquals(LinkWire.KIND_JSON_Z, plains.last()[0])
        val joined = plains.fold(ByteArray(0)) { acc, plain -> acc + plain.copyOfRange(1, plain.size) }
        assertArrayEquals(json, LinkWire.inflate(joined, 16 shl 20))
    }

    @Test
    fun leavesJsonPlainWhenOffShortOrNoSmaller() {
        val json = ByteArray(4000) { 'a'.code.toByte() }
        assertEquals(LinkWire.KIND_JSON, LinkWire.jsonPlains(json, compress = false, room = 65_000).single()[0])
        val short = "{\"t\":\"pong\"}".toByteArray()
        assertArrayEquals(LinkWire.json("{\"t\":\"pong\"}"), LinkWire.jsonPlains(short, compress = true, room = 65_000).single())
        val noise = ByteArray(4000).also { java.util.Random(1).nextBytes(it) }
        assertNull(LinkWire.deflate(noise))
        assertEquals(LinkWire.KIND_JSON, LinkWire.jsonPlains(noise, compress = true, room = 65_000).last()[0])
        val plains = LinkWire.jsonPlains(json, compress = false, room = 1000)
        assertEquals(listOf(LinkWire.KIND_JSON_PART, LinkWire.KIND_JSON_PART, LinkWire.KIND_JSON_PART, LinkWire.KIND_JSON), plains.map { it[0] })
    }

    @Test(expected = NoiseException::class)
    fun refusesToInflatePastTheCap() {
        val zeros = ByteArray(2 shl 20)
        val packed = Deflater(Deflater.DEFAULT_COMPRESSION, true).run {
            setInput(zeros)
            finish()
            val buffer = ByteArray(64 * 1024)
            val n = deflate(buffer)
            end()
            buffer.copyOf(n)
        }
        LinkWire.inflate(packed, 1 shl 20)
    }

    @Test
    fun brokenDeflateIsNull() {
        val packed = body(nodeFrame)
        assertNull(LinkWire.inflate(packed.copyOf(packed.size / 2), 16 shl 20))
        assertNull(LinkWire.inflate(byteArrayOf(1, 2, 3, 4, 5), 16 shl 20))
    }

    @Test
    fun sameOnlyForAComputerThatListsIt() {
        val data = JSONObject().put("threads", JSONArray().put("a").put("b"))
        val request = JSONObject().put("t", "sms.threads").put("id", 4)
        assertFalse(LinkSame.reply(emptySet(), "sms.threads", request, JSONObject(data.toString())).has("hash"))
        val first = LinkSame.reply(setOf(LinkSame.FEATURE), "sms.threads", request, JSONObject(data.toString()))
        val hash = first.getString("hash")
        assertEquals(16, hash.length)
        assertEquals(LinkSame.hash(JSONObject(data.toString())), hash)
        val again = LinkSame.reply(setOf(LinkSame.FEATURE), "sms.threads", JSONObject(request.toString()).put("have", hash), JSONObject(data.toString()))
        assertEquals("{\"same\":true}", again.toString())
        val changed = JSONObject().put("threads", JSONArray().put("a").put("b").put("c"))
        val fresh = LinkSame.reply(setOf(LinkSame.FEATURE), "sms.threads", JSONObject(request.toString()).put("have", hash), changed)
        assertTrue(fresh.has("threads"))
        assertTrue(fresh.getString("hash") != hash)
    }

    @Test
    fun streamsAndOtherRequestsCarryNoHash() {
        val features = setOf(LinkSame.FEATURE)
        val streamed = LinkSame.reply(features, "photos.recent", JSONObject(), JSONObject().put("stream", 6))
        assertFalse(streamed.has("hash"))
        assertFalse(LinkSame.reply(features, "photos.get", JSONObject(), JSONObject().put("size", 10)).has("hash"))
        assertFalse(LinkSame.reply(features, "contacts.list", JSONObject(), JSONObject().put("rev", "r1")).has("hash"))
    }
}

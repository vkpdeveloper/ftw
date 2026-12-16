package com.vkpdeveloper.ftw.link.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64

class AdbCertTest {
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val public = pair.public as RSAPublicKey

    @Test
    fun `the public key is in Android's adb format`() {
        val bytes = AdbCert.encode(public)
        assertEquals(524, bytes.size)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, buf.int)
        val n0inv = buf.int.toLong() and 0xffffffffL
        val n = Spake2.leInt(bytes.copyOfRange(8, 264))
        val rr = Spake2.leInt(bytes.copyOfRange(264, 520))
        assertEquals(public.modulus, n)
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(n), rr)
        // n0inv * n == -1 mod 2^32
        assertEquals(0xffffffffL, BigInteger.valueOf(n0inv).multiply(n).mod(BigInteger.ONE.shiftLeft(32)).toLong())
        assertEquals(65537, ByteBuffer.wrap(bytes, 520, 4).order(ByteOrder.LITTLE_ENDIAN).int)
    }

    @Test
    fun `base64 matches the standard one`() {
        for (size in 0..10) {
            val data = ByteArray(size) { (it * 37 + size).toByte() }
            assertEquals(Base64.getEncoder().encodeToString(data), AdbCert.base64(data))
        }
        val key = AdbKeyMaterial(pair.private, public, AdbCert.selfSigned(pair.private, public))
        assertTrue(key.adbPublicKey.endsWith(" calmos@phone"))
        assertEquals(Base64.getEncoder().encodeToString(AdbCert.encode(public)), key.adbPublicKey.substringBefore(' '))
    }

    @Test
    fun `the certificate is self-signed for the key`() {
        val cert = AdbCert.selfSigned(pair.private, public)
        cert.verify(public)
        assertEquals(public, cert.publicKey)
        assertEquals("SHA256withRSA", cert.sigAlgName)
    }
}

package com.vkpdeveloper.ftw.link.adb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.net.Socket
import java.security.Principal
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

/** CalmOS's adb key, its certificate, and what adb and TLS need from them. */
class AdbKeyMaterial(val privateKey: PrivateKey, val publicKey: RSAPublicKey, val certificate: X509Certificate) {
    /** The public key as adb writes it in adb_keys: base64 of Android's encoding, then a name. */
    val adbPublicKey: String get() = AdbCert.base64(AdbCert.encode(publicKey)) + " " + NAME

    /** Hands this key and certificate to TLS for any server that asks. */
    fun keyManager(): X509ExtendedKeyManager = object : X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getCertificateChain(alias: String?) = arrayOf(certificate)
        override fun getPrivateKey(alias: String?) = privateKey
    }

    companion object {
        const val NAME = "calmos@phone"
        private const val ALIAS = "adb"
    }
}

/** What adb needs from an RSA key, in plain Java so it can be checked off the phone. */
object AdbCert {
    /** Android's adb public key encoding (android_pubkey_encode): 524 bytes, little-endian. */
    fun encode(key: RSAPublicKey): ByteArray {
        val words = 64
        val n = key.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32 - n.mod(r32).modInverse(r32)
        val rr = BigInteger.ONE.shiftLeft(4096).mod(n)
        val out = ByteArrayOutputStream()
        fun u32(v: Long) = repeat(4) { out.write((v ushr (8 * it) and 0xff).toInt()) }
        u32(words.toLong())
        u32(n0inv.toLong())
        out.write(Spake2.leBytes(n, 256))
        out.write(Spake2.leBytes(rr, 256))
        u32(key.publicExponent.toLong())
        return out.toByteArray()
    }

    private const val BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /** Standard base64 with padding (java.util.Base64 needs a newer Android than CalmOS supports). */
    fun base64(bytes: ByteArray): String = buildString {
        for (i in bytes.indices step 3) {
            val b0 = bytes[i].toInt() and 0xff
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xff else -1
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xff else -1
            append(BASE64[b0 shr 2])
            append(BASE64[(b0 and 3 shl 4) or (if (b1 < 0) 0 else b1 shr 4)])
            append(if (b1 < 0) '=' else BASE64[(b1 and 15 shl 2) or (if (b2 < 0) 0 else b2 shr 6)])
            append(if (b2 < 0) '=' else BASE64[b2 and 63])
        }
    }

    /** A self-signed certificate for [public], built by hand so no extra library is needed. */
    fun selfSigned(private: PrivateKey, public: RSAPublicKey): X509Certificate {
        val sha256Rsa = Der.seq(Der.oid(byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x0b)), Der.NULL)
        val name = Der.seq(Der.set(Der.seq(Der.oid(byteArrayOf(0x55, 0x04, 0x03)), Der.utf8("CalmOS Dev Mode"))))
        val validity = Der.seq(Der.utcTime("700102000000Z"), Der.utcTime("491231235959Z"))
        val tbs = Der.seq(
            Der.tag(0xa0, Der.int(BigInteger.valueOf(2))),
            Der.int(BigInteger.ONE),
            sha256Rsa,
            name,
            validity,
            name,
            public.encoded,
        )
        val signature = Signature.getInstance("SHA256withRSA").apply { initSign(private); update(tbs) }.sign()
        val cert = Der.seq(tbs, sha256Rsa, Der.bitString(signature))
        return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(cert)) as X509Certificate
    }
}

/** The little DER an X.509 certificate needs. */
internal object Der {
    val NULL = byteArrayOf(0x05, 0x00)

    fun tag(tag: Int, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { all, part -> all + part }
        return byteArrayOf(tag.toByte()) + length(body.size) + body
    }

    fun seq(vararg parts: ByteArray) = tag(0x30, *parts)
    fun set(vararg parts: ByteArray) = tag(0x31, *parts)
    fun oid(encoded: ByteArray) = tag(0x06, encoded)
    fun int(value: BigInteger) = tag(0x02, value.toByteArray())
    fun utf8(text: String) = tag(0x0c, text.toByteArray(Charsets.UTF_8))
    fun utcTime(text: String) = tag(0x17, text.toByteArray(Charsets.US_ASCII))
    fun bitString(bytes: ByteArray) = tag(0x03, byteArrayOf(0) + bytes)

    private fun length(size: Int): ByteArray = when {
        size < 0x80 -> byteArrayOf(size.toByte())
        size < 0x100 -> byteArrayOf(0x81.toByte(), size.toByte())
        size < 0x10000 -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
        else -> byteArrayOf(0x83.toByte(), (size shr 16).toByte(), (size shr 8).toByte(), size.toByte())
    }
}

package com.vkpdeveloper.ftw.link.adb

import java.net.Socket
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** Keys and a TLS server context for tests that play the phone's adbd. */
internal object AdbFakes {
    fun key(): AdbKeyMaterial {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val public = pair.public as RSAPublicKey
        return AdbKeyMaterial(pair.private, public, AdbCert.selfSigned(pair.private, public))
    }

    /** A TLS 1.3 server that records the client's certificate. */
    fun server(key: AdbKeyMaterial, seen: MutableList<X509Certificate>): SSLContext = SSLContext.getInstance("TLSv1.3").apply {
        val keys = object : X509ExtendedKeyManager() {
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf("s")
            override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = "s"
            override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = "s"
            override fun getCertificateChain(alias: String?) = arrayOf(key.certificate)
            override fun getPrivateKey(alias: String?) = key.privateKey
        }
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String?) { seen += chain[0] }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        init(arrayOf(keys), arrayOf(trust), SecureRandom())
    }
}

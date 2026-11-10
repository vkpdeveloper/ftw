package com.vkpdeveloper.ftw.link

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The phone's one static X25519 key, made on first use. The private half is
 * stored encrypted by [WRAP_ALIAS], a non-exportable AES-GCM key in the
 * Android Keystore; the public key and the ciphertext live in `files/link/`,
 * which no backup copies (see the backup rules). Losing either means making
 * a new key, and every computer has to pair again.
 */
object LinkKeys {
    private const val WRAP_ALIAS = "calmos_companion_wrap"
    private const val KEYSTORE = "AndroidKeyStore"

    @Volatile private var cached: NoiseKeyPair? = null

    fun staticKey(context: Context): NoiseKeyPair = cached ?: synchronized(this) {
        cached ?: (load(context) ?: create(context)).also { cached = it }
    }

    fun fingerprint(context: Context): String = LinkWire.fingerprint(staticKey(context).public)

    private fun dir(context: Context) = File(context.filesDir, "link").apply { mkdirs() }

    private fun load(context: Context): NoiseKeyPair? {
        val file = File(dir(context), "static.bin")
        if (!file.exists()) return null
        return runCatching {
            val bytes = file.readBytes()
            val iv = bytes.copyOfRange(0, 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, iv))
            NoiseKeyPair.fromPrivate(cipher.doFinal(bytes.copyOfRange(12, bytes.size)))
        }.getOrNull()
    }

    private fun create(context: Context): NoiseKeyPair {
        val pair = NoiseKeyPair.generate()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrapKey())
        val sealed = cipher.iv + cipher.doFinal(pair.private)
        File(dir(context), "static.bin").writeBytes(sealed)
        File(dir(context), "static.pub").writeBytes(pair.public)
        // A new key means every old pairing is meaningless.
        LinkPeers.clear(context)
        return pair
    }

    private fun wrapKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(WRAP_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(WRAP_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}

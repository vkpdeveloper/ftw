package com.vkpdeveloper.ftw.link.adb

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps the RSA key CalmOS signs in to the phone's own adb with, the way a
 * computer's adb does: paired once with a Wireless debugging code, then used
 * for every connection. It is saved only in CalmOS's private files, wrapped with a key from
 * the Android Keystore, and never leaves the phone.
 */
object AdbKey {
    private const val DIR = "dev-shell"
    private const val FILE = "adbkey"
    private const val WRAP_ALIAS = "calmos_dev_shell_wrap"

    /** Kept until [forget], so a command doesn't unwrap the key and sign its certificate again. */
    private var loaded: AdbKeyMaterial? = null

    /** The saved key, or a new one saved for next time. */
    @Synchronized
    fun get(context: Context): AdbKeyMaterial {
        loaded?.let { return it }
        val file = File(File(context.noBackupFilesDir, DIR).apply { mkdirs() }, FILE)
        val saved = runCatching { if (file.exists()) unwrap(file.readBytes()) else null }.getOrNull()
        val private = saved?.let { KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(it)) } ?: run {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
            file.writeBytes(wrap(pair.private.encoded))
            pair.private
        }
        val crt = private as RSAPrivateCrtKey
        val public = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(crt.modulus, crt.publicExponent)) as RSAPublicKey
        return AdbKeyMaterial(private, public, AdbCert.selfSigned(private, public)).also { loaded = it }
    }

    /** Whether this install has a key; a restore or a new phone has none, so its pairing is gone. */
    fun exists(context: Context): Boolean = File(File(context.noBackupFilesDir, DIR), FILE).exists()

    /** Forgets the key, so the next pairing starts over. */
    @Synchronized
    /** Deletes the key; false when the file is still there. */
    fun forget(context: Context): Boolean {
        loaded = null
        val file = File(File(context.noBackupFilesDir, DIR), FILE)
        file.delete()
        return !file.exists()
    }

    private fun wrapKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(WRAP_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(WRAP_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    private fun wrap(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, wrapKey()) }
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    private fun unwrap(data: ByteArray): ByteArray {
        val ivSize = data[0].toInt()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, data, 1, ivSize))
        return cipher.doFinal(data, 1 + ivSize, data.size - 1 - ivSize)
    }
}

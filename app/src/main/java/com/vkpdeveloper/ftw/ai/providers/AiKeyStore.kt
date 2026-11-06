package com.vkpdeveloper.ftw.ai.providers

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import com.vkpdeveloper.ftw.ai.AiProviderId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * API keys for Bring your own key (N09), encrypted with an Android Keystore
 * key in noBackupFilesDir. Never in config.json, Prefs, logs or any backup:
 * a restored phone asks for its keys again.
 */
class AiKeyStore(context: Context) {
    private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE))

    suspend fun get(provider: AiProviderId): String? = withContext(Dispatchers.IO) {
        mutex.withLock { readAll()[provider.id] }
    }

    suspend fun has(provider: AiProviderId): Boolean = !get(provider).isNullOrBlank()

    suspend fun set(provider: AiProviderId, key: String?) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val keys = readAll().toMutableMap()
            if (key.isNullOrBlank()) keys.remove(provider.id) else keys[provider.id] = key.trim()
            writeAll(keys)
        }
    }

    private fun readAll(): Map<String, String> {
        if (!file.baseFile.exists()) return emptyMap()
        return runCatching {
            val envelope = file.openRead().use { JSONObject(String(it.readBytes(), Charsets.UTF_8)) }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(envelope.getString("iv"), Base64.NO_WRAP)))
            val json = JSONObject(String(cipher.doFinal(Base64.decode(envelope.getString("ciphertext"), Base64.NO_WRAP)), Charsets.UTF_8))
            json.keys().asSequence().associateWith { json.getString(it) }
        }.getOrElse {
            // Unreadable (Keystore key gone after a restore): start over, the person re-enters keys.
            file.delete()
            emptyMap()
        }
    }

    private fun writeAll(keys: Map<String, String>) {
        if (keys.isEmpty()) {
            file.delete()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val envelope = JSONObject()
            .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("ciphertext", Base64.encodeToString(cipher.doFinal(JSONObject(keys).toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
        val output = file.startWrite()
        try {
            output.write(envelope.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        val mutex = Mutex()
        const val FILE = "ai_keys.enc"
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "ftw_ai_keys_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

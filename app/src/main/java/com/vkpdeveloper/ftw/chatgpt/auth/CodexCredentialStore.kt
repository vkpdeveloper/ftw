package com.vkpdeveloper.ftw.chatgpt.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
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

class CodexCredentialStore(context: Context) {
    private val atomicFile = AtomicFile(File(context.noBackupFilesDir, CREDENTIAL_FILE))
    private val mutex = Mutex()

    suspend fun read(): CodexCredentials? = withContext(Dispatchers.IO) {
        mutex.withLock { readUnlocked() }
    }

    suspend fun write(credentials: CodexCredentials) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val plainText = JSONObject()
                .put("access_token", credentials.accessToken)
                .put("refresh_token", credentials.refreshToken)
                .put("id_token", credentials.idToken)
                .put("account_id", credentials.accountId)
                .put("expires_at", credentials.expiresAtEpochMs)
                .toString()
                .toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val envelope = JSONObject()
                .put("version", 1)
                .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .put("ciphertext", Base64.encodeToString(cipher.doFinal(plainText), Base64.NO_WRAP))
                .toString()
                .toByteArray(Charsets.UTF_8)
            val output = atomicFile.startWrite()
            try {
                output.write(envelope)
                atomicFile.finishWrite(output)
            } catch (error: Throwable) {
                atomicFile.failWrite(output)
                throw error
            }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            atomicFile.delete()
            val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    private fun readUnlocked(): CodexCredentials? {
        if (!atomicFile.baseFile.exists()) return null
        return runCatching {
            val envelope = atomicFile.openRead().use { JSONObject(String(it.readBytes(), Charsets.UTF_8)) }
            require(envelope.optInt("version") == 1)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val iv = Base64.decode(envelope.getString("iv"), Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            val encrypted = Base64.decode(envelope.getString("ciphertext"), Base64.NO_WRAP)
            val json = JSONObject(String(cipher.doFinal(encrypted), Charsets.UTF_8))
            CodexCredentials(
                accessToken = json.getString("access_token"),
                refreshToken = json.getString("refresh_token"),
                idToken = json.optString("id_token").takeIf(String::isNotBlank),
                accountId = json.getString("account_id"),
                expiresAtEpochMs = json.getLong("expires_at"),
            )
        }.getOrElse {
            atomicFile.delete()
            null
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val CREDENTIAL_FILE = "chatgpt_credentials.enc"
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "ftw_chatgpt_credentials_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

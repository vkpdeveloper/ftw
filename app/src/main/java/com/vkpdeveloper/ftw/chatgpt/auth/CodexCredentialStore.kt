package com.vkpdeveloper.ftw.chatgpt.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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

internal data class CodexCredentialSnapshot(val credentials: CodexCredentials?, val version: Long)

class CodexCredentialStore(context: Context) {
    private val atomicFile = AtomicFile(File(context.noBackupFilesDir, CREDENTIAL_FILE))

    suspend fun read(): CodexCredentials? = readSnapshot().credentials

    internal suspend fun readSnapshot(): CodexCredentialSnapshot = withContext(Dispatchers.IO) {
        mutex.withLock { CodexCredentialSnapshot(readUnlocked(), version) }
    }

    suspend fun write(credentials: CodexCredentials) = withContext(Dispatchers.IO) {
        mutex.withLock {
            writeUnlocked(credentials)
        }
    }

    internal suspend fun writeIfCurrent(
        snapshot: CodexCredentialSnapshot,
        credentials: CodexCredentials,
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (snapshot.version != version) return@withLock false
            writeUnlocked(credentials)
            true
        }
    }

    suspend fun clear() = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock { clearUnlocked() }
    }

    internal suspend fun clearIfCurrent(snapshot: CodexCredentialSnapshot) =
        withContext(NonCancellable + Dispatchers.IO) {
            mutex.withLock {
                if (snapshot.version == version) clearUnlocked()
            }
        }

    private fun writeUnlocked(credentials: CodexCredentials) {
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
            changed()
        } catch (error: Throwable) {
            atomicFile.failWrite(output)
            throw error
        }
    }

    private fun clearUnlocked() {
        changed()
        atomicFile.delete()
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        check(!atomicFile.baseFile.exists()) { "ChatGPT credentials could not be removed" }
    }

    private fun readUnlocked(): CodexCredentials? {
        if (!atomicFile.baseFile.exists()) return null
        // Taken before the file is read, so one replaced meanwhile is read again next time.
        val modifiedAt = atomicFile.baseFile.lastModified()
        held?.let { if (heldModifiedAt == modifiedAt) return it }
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
        }.onSuccess {
            held = it
            heldModifiedAt = modifiedAt
        }.getOrElse {
            changed()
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

    companion object {
        private val mutableChanges = MutableStateFlow(0L)
        internal val changes = mutableChanges.asStateFlow()

        private fun changed() {
            held = null
            version++
            mutableChanges.value = version
        }

        // Settings and chat have separate stores for the same file and key.
        private val mutex = Mutex()
        private var version = 0L
        // The decrypted file, since each decrypt is a call to the keystore process. Guarded by [mutex].
        private var held: CodexCredentials? = null
        private var heldModifiedAt = 0L
        private const val CREDENTIAL_FILE = "chatgpt_credentials.enc"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "ftw_chatgpt_credentials_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

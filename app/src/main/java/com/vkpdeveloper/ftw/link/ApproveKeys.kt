package com.vkpdeveloper.ftw.link

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The phone's keys for unlocking a computer and approving on it
 * (docs/companion-protocol-unlock.md), all made in the Android Keystore,
 * StrongBox where the phone has one, and never leaving it:
 *
 * - [UNLOCK]: P-256, signs the answer to `unlock.ask` with no prompt. Used
 *   only while the phone is unlocked and was unlocked by its owner lately.
 * - [APPROVE]: P-256, needs a strong biometric for every single signature.
 *   Signs `sudo.ask` answers, and `unlock.ask` answers in Ask on phone first.
 *   A new fingerprint enrolled on the phone voids it, and computers have to
 *   be set up again.
 * - [WRAP]: AES-GCM, seals each computer's password key K at rest.
 *
 * Public keys go out as base64 SubjectPublicKeyInfo DER, which is what the
 * computer and pam_calmos read.
 */
internal object ApproveKeys {
    const val UNLOCK = "calmos_unlock"
    const val APPROVE = "calmos_approve"
    /** P-256, a strong biometric for every signature: the SSH key a computer's agent offers (LinkSecrets). */
    const val SSH = "calmos_ssh"
    private val BIOMETRIC = setOf(APPROVE, SSH)
    private const val WRAP = "calmos_unlock_wrap"
    private const val KEYSTORE = "AndroidKeyStore"
    const val SIGNATURE = "SHA256withECDSA"

    private fun store(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    /** [alias]'s public key, base64 SPKI, made first when missing. */
    @Synchronized
    fun publicKey(context: Context, alias: String): String {
        val store = store()
        if (!store.containsAlias(alias)) create(context, alias)
        val encoded = store().getCertificate(alias)?.publicKey?.encoded ?: throw LinkError.failed("The phone could not make its key")
        return Base64.encodeToString(encoded, Base64.NO_WRAP)
    }

    fun exists(alias: String): Boolean = runCatching { store().containsAlias(alias) }.getOrDefault(false)

    fun privateKey(alias: String): PrivateKey =
        store().getKey(alias, null) as? PrivateKey ?: throw LinkError.failed("Set up unlocking again from the computer")

    /** A signature by [UNLOCK], which asks nobody. */
    fun signQuietly(context: Context, payload: ByteArray): ByteArray {
        publicKey(context, UNLOCK)
        return Signature.getInstance(SIGNATURE).run {
            initSign(privateKey(UNLOCK))
            update(payload)
            sign()
        }
    }

    /** A [Signature] ready to sign with [alias] ([APPROVE] or [SSH]), once a biometric prompt unlocks it. */
    fun approveSigner(context: Context, alias: String = APPROVE): Signature {
        require(alias in BIOMETRIC)
        publicKey(context, alias)
        return try {
            Signature.getInstance(SIGNATURE).apply { initSign(privateKey(alias)) }
        } catch (e: KeyPermanentlyInvalidatedException) {
            // A fingerprint was added or removed: the old key is gone for good, and computers pinned it.
            delete(alias)
            throw LinkError.failed("Fingerprints changed on the phone. Set up approvals again on the computer.")
        }
    }

    fun delete(alias: String) {
        runCatching { store().deleteEntry(alias) }
    }

    private fun create(context: Context, alias: String) {
        val strongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        try {
            generate(alias, strongBox)
        } catch (e: Exception) {
            if (!strongBox || !isStrongBoxRefusal(e)) throw e
            generate(alias, false)
        }
    }

    private fun isStrongBoxRefusal(e: Exception): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && (e is StrongBoxUnavailableException || e.cause is StrongBoxUnavailableException)

    private fun generate(alias: String, strongBox: Boolean) {
        val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
        if (alias in BIOMETRIC) {
            builder.setUserAuthenticationRequired(true)
            builder.setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            } else {
                @Suppress("DEPRECATION")
                builder.setUserAuthenticationValidityDurationSeconds(-1)
            }
        }
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) builder.setIsStrongBoxBacked(true)
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE).apply {
            initialize(builder.build())
            generateKeyPair()
        }
    }

    /** [plain] sealed by [WRAP]: IV then ciphertext. */
    fun wrap(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrapKey())
        return cipher.iv + cipher.doFinal(plain)
    }

    fun unwrap(sealed: ByteArray): ByteArray {
        if (sealed.size < 12 + 16) throw LinkError.failed("Set up unlocking again from the computer")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, sealed.copyOfRange(0, 12)))
        return cipher.doFinal(sealed.copyOfRange(12, sealed.size))
    }

    @Synchronized
    private fun wrapKey(): SecretKey {
        (store().getKey(WRAP, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(WRAP, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}

package com.vkpdeveloper.ftw.link

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat

/**
 * The fingerprint prompt for one [LinkApprovals] question, over whatever is
 * on screen. A fingerprint unlocks [ApproveKeys.APPROVE] for exactly one
 * signature over the question's payload; Cancel, a failure or leaving the
 * screen is a no. Shows no screen of its own.
 */
class LinkApproveActivity : AppCompatActivity() {
    private var answered = false
    private var id = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getIntExtra(LinkApprovals.EXTRA_ID, -1)
        val ask = LinkApprovals.take(id)
        if (ask == null || savedInstanceState != null) {
            finish()
            return
        }
        val signer = runCatching { ApproveKeys.approveSigner(this, ask.alias) }.getOrElse {
            // A new fingerprint voids the key: the computer has to set up again.
            done(null)
            return
        }
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val signature = runCatching {
                        result.cryptoObject?.signature?.run {
                            update(ask.payload)
                            sign()
                        }
                    }.getOrNull()
                    done(signature)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = done(null)
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(ask.title)
            .setDescription(ask.text)
            .setNegativeButtonText("Deny")
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setConfirmationRequired(true)
            .build()
        prompt.authenticate(info, BiometricPrompt.CryptoObject(signer))
    }

    private fun done(signature: ByteArray?) {
        if (answered) return
        answered = true
        LinkApprovals.answer(id, signature)
        finish()
    }

    override fun onDestroy() {
        // Leaving the prompt any other way is a no.
        if (!isChangingConfigurations) done(null)
        super.onDestroy()
    }
}
